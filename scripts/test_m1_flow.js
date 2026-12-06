// Manual end-to-end smoke for the M1 agent flow (git_ops / ACP / build_check).
//
// Everything environment-specific comes from env vars; nothing here points at a
// particular machine, database row, or customer repository:
//   AIWORKER_TOKEN         JWT (or pass as argv[2])
//   AIWORKER_BASE_URL      default http://localhost:18088
//   AIWORKER_WORKSPACE_ID  required
//   AIWORKER_AGENT_ID      required
//   AIWORKER_BRANCH        default req-20260331-ytbz
//   AIWORKER_REQ_DOC       absolute path of the requirement doc (step 3), optional
//
// Exits non-zero if any step fails or returns HTTP >= 400, so it can gate CI.
const http = require('http');
const https = require('https');

const TOKEN = process.argv[2] || process.env.AIWORKER_TOKEN;
const BASE_URL = process.env.AIWORKER_BASE_URL || 'http://localhost:18088';
const WS = process.env.AIWORKER_WORKSPACE_ID;
const AGENT = process.env.AIWORKER_AGENT_ID;
const BRANCH = process.env.AIWORKER_BRANCH || 'req-20260331-ytbz';
const REQ_DOC = process.env.AIWORKER_REQ_DOC || '';

function requireEnv(name, value) {
  if (!value) {
    console.error(`Missing required ${name}`);
    process.exit(1);
  }
}

requireEnv('AIWORKER_TOKEN (or argv[2])', TOKEN);
requireEnv('AIWORKER_WORKSPACE_ID', WS);
requireEnv('AIWORKER_AGENT_ID', AGENT);

const base = new URL(BASE_URL);
const client = base.protocol === 'https:' ? https : http;
const port = base.port || (base.protocol === 'https:' ? 443 : 80);

function request(method, path, payload) {
  return new Promise((resolve) => {
    const body = payload === undefined ? null : JSON.stringify(payload);
    const headers = {
      Authorization: 'Bearer ' + TOKEN,
      'X-Workspace-Id': WS,
    };
    if (body !== null) {
      headers['Content-Type'] = 'application/json';
      headers['Content-Length'] = Buffer.byteLength(body);
    }
    const req = client.request(
      { hostname: base.hostname, port, path: base.pathname.replace(/\/$/, '') + path, method, headers },
      res => {
        let d = '';
        res.on('data', c => (d += c));
        res.on('end', () => resolve({ status: res.statusCode, body: d }));
      }
    );
    req.on('error', e => resolve({ error: e.message }));
    if (body !== null) req.write(body);
    req.end();
  });
}

const post = (path, payload) => request('POST', path, payload);

let failed = false;

function step(title, result, limit = 500) {
  console.log(`\n=== ${title} ===`);
  if (result.error) {
    failed = true;
    console.error(result.error);
    return;
  }
  console.log(`HTTP ${result.status}`);
  console.log(result.body.slice(0, limit));
  if (result.status >= 400) failed = true;
}

(async () => {
  step('STEP 1: git status', await post(`/api/v1/agents/${AGENT}/chat`, {
    agentId: AGENT,
    message: '执行 git_ops action=status，查看当前分支和工作区状态',
    conversationId: 'm1-step1',
  }));

  step(`STEP 2: create branch ${BRANCH}`, await post(`/api/v1/agents/${AGENT}/chat`, {
    agentId: AGENT,
    message: `执行 git_ops action=createBranch branch=${BRANCH}，基础分支 dev`,
    conversationId: 'm1-step2',
  }));

  if (REQ_DOC) {
    step('STEP 3: ACP delegate to claude-code', await post(`/api/v1/agents/${AGENT}/chat`, {
      agentId: AGENT,
      message: `读取 ${REQ_DOC}，然后把内容发给 ACP claude-code 执行编码`,
      conversationId: 'm1-step3',
    }), 400);
  } else {
    console.log('\n=== STEP 3 skipped (set AIWORKER_REQ_DOC to run it) ===');
  }

  step('STEP 4: git status after ACP', await post(`/api/v1/agents/${AGENT}/chat`, {
    agentId: AGENT,
    message: '执行 git_ops action=status，确认 ACP 编码是否成功落地',
    conversationId: 'm1-step4',
  }));

  step('STEP 5: build_check', await post(`/api/v1/agents/${AGENT}/chat`, {
    agentId: AGENT,
    message: '执行 build_check action=compile，验证编码是否编译通过',
    conversationId: 'm1-step5',
  }), 400);

  console.log(failed ? '\n=== FAILED ===' : '\n=== DONE ===');
  process.exit(failed ? 1 : 0);
})().catch(e => {
  console.error(e);
  process.exit(1);
});