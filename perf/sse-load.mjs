#!/usr/bin/env node
/**
 * Zero-dependency SSE load driver for AIWorker's /api/v1/chat/stream.
 *
 * k6 has no first-class SSE support without a custom xk6-sse build, so this
 * script uses Node's built-in fetch to open N real SSE connections, parse the
 * event stream, and report TTFT / completion / disconnect / error percentiles.
 * It is intentionally dependency-free (Node >= 20) so CI can run it as-is.
 *
 * Usage (see perf/README.md for the full runbook):
 *   BASE_URL=http://localhost:8080 USERNAME=admin PASSWORD=... AGENT_ID=1 \
 *   CONCURRENCY=200 DURATION_SEC=600 node perf/sse-load.mjs
 *
 * Gate mode (non-zero exit when SLOs are breached):
 *   ... node perf/sse-load.mjs --gate
 *
 * Env:
 *   BASE_URL          server origin (default http://localhost:8080)
 *   TOKEN             pre-issued JWT (skips login when set)
 *   USERNAME/PASSWORD credentials used to fetch a token (default admin/admin123)
 *   AGENT_ID          agent to chat with (required)
 *   CONCURRENCY       parallel streams (default 50)
 *   RAMP_MS           delay between worker starts, ms (default 50)
 *   DURATION_SEC      per-stream deadline before abort (default 300)
 *   HOLD_SEC          sustained mode: each worker loops new conversations until
 *                     this many seconds elapse (default 0 = single burst)
 *   SLOW_RATIO        fraction of clients that read with artificial delay (default 0.1)
 *   SLOW_DELAY_MS     per-chunk delay for slow clients (default 150)
 *   MESSAGE           prompt sent to every conversation (default "只回复 ok")
 *   THINKING_LEVEL    optional thinking level forwarded to the API
 *   OUTPUT            optional path to also write the JSON summary
 *   --gate            enforce TTFT_P95_MS / ERROR_RATE_MAX / DISCONNECT_RATE_MAX
 *   TTFT_P95_MS       gate: p95 time-to-first-token, ms (default 5000)
 *   ERROR_RATE_MAX    gate: fraction of http/transport errors (default 0.01)
 *   DISCONNECT_RATE_MAX gate: fraction of streams that never reached done (default 0.02)
 */

import { writeFileSync } from 'node:fs';

const argv = process.argv.slice(2);
const env = process.env;

const cfg = {
  baseUrl: (env.BASE_URL || 'http://localhost:8080').replace(/\/+$/, ''),
  token: env.TOKEN || '',
  username: env.USERNAME || 'admin',
  password: env.PASSWORD || 'admin123',
  agentId: env.AGENT_ID ? Number(env.AGENT_ID) : null,
  concurrency: int(env.CONCURRENCY, 50),
  rampMs: int(env.RAMP_MS, 50),
  durationSec: int(env.DURATION_SEC, 300),
  holdSec: int(env.HOLD_SEC, 0),
  slowRatio: float(env.SLOW_RATIO, 0.1),
  slowDelayMs: int(env.SLOW_DELAY_MS, 150),
  message: env.MESSAGE || '只回复 ok',
  thinkingLevel: env.THINKING_LEVEL || '',
  output: env.OUTPUT || '',
  gate: argv.includes('--gate'),
  ttftP95Max: int(env.TTFT_P95_MS, 5000),
  errorRateMax: float(env.ERROR_RATE_MAX, 0.01),
  disconnectRateMax: float(env.DISCONNECT_RATE_MAX, 0.02),
};

if (!cfg.agentId) {
  console.error('AGENT_ID is required');
  process.exit(1);
}

const runId = `load-${Date.now().toString(36)}`;
const results = [];

function int(v, d) { const n = Number(v); return Number.isFinite(n) ? Math.trunc(n) : d; }
function float(v, d) { const n = Number(v); return Number.isFinite(n) ? n : d; }
function sleep(ms) { return new Promise((r) => setTimeout(r, ms)); }

async function login() {
  if (cfg.token) return cfg.token;
  const res = await fetch(`${cfg.baseUrl}/api/v1/auth/login`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ username: cfg.username, password: cfg.password }),
  });
  const body = await res.json().catch(() => null);
  const token = body?.data?.token;
  if (!res.ok || !token) {
    throw new Error(`login failed: HTTP ${res.status} ${JSON.stringify(body)}`);
  }
  return token;
}

function parseSseBlock(block) {
  let event = 'message';
  const dataLines = [];
  for (const line of block.split('\n')) {
    if (!line || line.startsWith(':')) continue;
    const idx = line.indexOf(':');
    const key = idx === -1 ? line : line.slice(0, idx);
    const value = idx === -1 ? '' : line.slice(idx + 1).replace(/^ /, '');
    if (key === 'event') event = value;
    else if (key === 'data') dataLines.push(value);
  }
  if (dataLines.length === 0) return null;
  const raw = dataLines.join('\n');
  let data;
  try { data = JSON.parse(raw); } catch { data = raw; }
  return { event, data };
}

function sleepMs(ms) { return new Promise((r) => setTimeout(r, ms)); }

async function runOne(index, iteration, token) {
  const slow = Math.random() < cfg.slowRatio;
  const conversationId = `${runId}-w${index}-i${iteration}`;
  const controller = new AbortController();
  const deadline = setTimeout(() => controller.abort(), cfg.durationSec * 1000);
  const startedAt = performance.now();
  const out = {
    index, conversationId, slow,
    ttftMs: null, totalMs: null, status: null, kind: 'ok',
    events: 0, bytes: 0,
  };

  try {
    const res = await fetch(`${cfg.baseUrl}/api/v1/chat/stream`, {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        Accept: 'text/event-stream',
        Authorization: `Bearer ${token}`,
      },
      body: JSON.stringify({
        agentId: cfg.agentId,
        conversationId,
        message: cfg.message,
        ...(cfg.thinkingLevel ? { thinkingLevel: cfg.thinkingLevel } : {}),
      }),
      signal: controller.signal,
    });
    if (!res.ok || !res.body) {
      out.kind = 'http_error';
      out.status = `HTTP ${res.status}`;
      out.totalMs = performance.now() - startedAt;
      return out;
    }

    const reader = res.body.getReader();
    const decoder = new TextDecoder();
    let buffer = '';
    let streamDone = false;

    while (!streamDone) {
      const { value, done } = await reader.read();
      if (done) break;
      out.bytes += value.byteLength;
      buffer += decoder.decode(value, { stream: true });

      let sep;
      while ((sep = buffer.indexOf('\n\n')) >= 0) {
        const block = buffer.slice(0, sep);
        buffer = buffer.slice(sep + 2);
        const evt = parseSseBlock(block);
        if (!evt) continue;
        out.events += 1;

        if (out.ttftMs === null
            && (evt.event === 'content_delta' || evt.event === 'thinking_delta')) {
          out.ttftMs = performance.now() - startedAt;
        }
        if (evt.event === 'done') {
          out.status = (evt.data && evt.data.status) || 'completed';
          streamDone = true;
          controller.abort();
          break;
        }
      }

      if (slow && !streamDone) {
        await sleep(cfg.slowDelayMs);
      }
    }
  } catch (err) {
    if (out.status) {
      // abort() fired right after the terminal done event — expected.
    } else if (err && err.name === 'AbortError') {
      out.kind = 'deadline';
    } else {
      out.kind = 'transport';
      out.status = String((err && err.message) || err);
    }
  } finally {
    clearTimeout(deadline);
    if (out.totalMs === null) out.totalMs = performance.now() - startedAt;
  }
  return out;
}

async function runWorker(index, token) {
  if (cfg.holdSec <= 0) return [await runOne(index, 0, token)];
  const out = [];
  const stopAt = Date.now() + cfg.holdSec * 1000;
  let iteration = 0;
  while (Date.now() < stopAt) {
    out.push(await runOne(index, iteration, token));
    iteration += 1;
    await sleepMs(0);
  }
  return out;
}

function pct(values, p) {
  const sorted = values.filter((v) => Number.isFinite(v)).sort((a, b) => a - b);
  if (sorted.length === 0) return null;
  const rank = Math.min(sorted.length - 1, Math.ceil((p / 100) * sorted.length) - 1);
  return sorted[rank];
}

function round(v) { return v === null ? null : Math.round(v); }

async function main() {
  const token = await login();
  console.log(`[sse-load] ${cfg.baseUrl} agent=${cfg.agentId} concurrency=${cfg.concurrency} `
    + `duration=${cfg.durationSec}s slow=${Math.round(cfg.slowRatio * 100)}%`);
  const startedAt = performance.now();

  const tasks = [];
  for (let i = 0; i < cfg.concurrency; i += 1) {
    tasks.push(runWorker(i, token));
    if (cfg.rampMs > 0 && i < cfg.concurrency - 1) await sleep(cfg.rampMs);
  }
  const finished = await Promise.all(tasks);
  for (const batch of finished) results.push(...batch);

  const wallSec = (performance.now() - startedAt) / 1000;
  const ttfts = results.filter((r) => r.kind === 'ok').map((r) => r.ttftMs);
  const totals = results.filter((r) => r.kind === 'ok').map((r) => r.totalMs);
  const httpErrors = results.filter((r) => r.kind === 'http_error').length;
  const transportErrors = results.filter((r) => r.kind === 'transport').length;
  const deadlines = results.filter((r) => r.kind === 'deadline').length;
  const completed = results.filter((r) => r.status && r.kind === 'ok').length;
  const errorRate = (httpErrors + transportErrors) / results.length;
  const disconnectRate = deadlines / results.length;

  const summary = {
    runId,
    baseUrl: cfg.baseUrl,
    agentId: cfg.agentId,
    concurrency: cfg.concurrency,
    wallSec: Math.round(wallSec),
    streams: results.length,
    completed,
    httpErrors,
    transportErrors,
    deadlines,
    errorRate: Number(errorRate.toFixed(4)),
    disconnectRate: Number(disconnectRate.toFixed(4)),
    ttftMs: {
      p50: round(pct(ttfts, 50)),
      p95: round(pct(ttfts, 95)),
      p99: round(pct(ttfts, 99)),
      max: round(pct(ttfts, 100)),
      samples: ttfts.length,
    },
    totalMs: {
      p50: round(pct(totals, 50)),
      p95: round(pct(totals, 95)),
      p99: round(pct(totals, 99)),
      max: round(pct(totals, 100)),
    },
  };

  console.log('\n[sse-load] summary');
  console.log(`  streams: ${summary.streams}  completed: ${summary.completed}  wall: ${summary.wallSec}s`);
  console.log(`  errors: http=${httpErrors} transport=${transportErrors} `
    + `deadline=${deadlines}  errorRate=${summary.errorRate}  disconnectRate=${summary.disconnectRate}`);
  console.log(`  TTFT ms: p50=${summary.ttftMs.p50} p95=${summary.ttftMs.p95} `
    + `p99=${summary.ttftMs.p99} max=${summary.ttftMs.max} (n=${summary.ttftMs.samples})`);
  console.log(`  total ms: p50=${summary.totalMs.p50} p95=${summary.totalMs.p95} `
    + `p99=${summary.totalMs.p99}`);

  if (cfg.output) {
    writeFileSync(cfg.output, JSON.stringify({ summary, results }, null, 2));
    console.log(`[sse-load] wrote ${cfg.output}`);
  }

  if (cfg.gate) {
    const breaches = [];
    if (summary.ttftMs.samples === 0) breaches.push('no TTFT samples collected');
    else if (summary.ttftMs.p95 > cfg.ttftP95Max) {
      breaches.push(`TTFT p95 ${summary.ttftMs.p95}ms > ${cfg.ttftP95Max}ms`);
    }
    if (summary.errorRate > cfg.errorRateMax) {
      breaches.push(`errorRate ${summary.errorRate} > ${cfg.errorRateMax}`);
    }
    if (summary.disconnectRate > cfg.disconnectRateMax) {
      breaches.push(`disconnectRate ${summary.disconnectRate} > ${cfg.disconnectRateMax}`);
    }
    if (breaches.length > 0) {
      console.error(`[sse-load] GATE FAILED: ${breaches.join('; ')}`);
      process.exit(2);
    }
    console.log('[sse-load] gate passed');
  }
}

main().catch((err) => {
  console.error('[sse-load] fatal:', err);
  process.exit(1);
});