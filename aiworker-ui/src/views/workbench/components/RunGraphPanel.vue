<template>
  <section class="panel">
    <div v-if="nodes.length" class="graph-head">
      <div class="legend">
        <span class="legend-item"><i class="dot st-running"></i>{{ t('runWorkbench.graph.legend.running') }}</span>
        <span class="legend-item"><i class="dot st-succeeded"></i>{{ t('runWorkbench.graph.legend.succeeded') }}</span>
        <span class="legend-item"><i class="dot st-failed"></i>{{ t('runWorkbench.graph.legend.failed') }}</span>
        <span class="legend-item"><i class="dot st-pending"></i>{{ t('runWorkbench.graph.legend.pending') }}</span>
      </div>
      <span v-if="derived" class="derived-chip">{{ t('runWorkbench.graph.derived') }}</span>
      <span v-if="live" class="live-chip">
        <span class="live-dot"></span>{{ t('runWorkbench.graph.live') }}
      </span>
    </div>
    <div v-if="error" class="panel-error">{{ error }}</div>
    <div v-else-if="loading && !graph" class="panel-hint">{{ t('runWorkbench.graph.loading') }}</div>
    <div v-else-if="!nodes.length" class="panel-hint">{{ t('runWorkbench.graph.empty') }}</div>
    <div v-else class="graph-scroll">
      <svg :width="width" :height="height" class="graph-svg" role="img" :aria-label="t('runWorkbench.tabs.graph')">
        <defs>
          <marker id="arrow-default" markerWidth="9" markerHeight="9" refX="8" refY="4.5" orient="auto">
            <path d="M0,0 L9,4.5 L0,9 z" class="marker-default" />
          </marker>
          <marker id="arrow-done" markerWidth="9" markerHeight="9" refX="8" refY="4.5" orient="auto">
            <path d="M0,0 L9,4.5 L0,9 z" class="marker-done" />
          </marker>
          <marker id="arrow-flow" markerWidth="9" markerHeight="9" refX="8" refY="4.5" orient="auto">
            <path d="M0,0 L9,4.5 L0,9 z" class="marker-flow" />
          </marker>
          <marker id="arrow-failure" markerWidth="9" markerHeight="9" refX="8" refY="4.5" orient="auto">
            <path d="M0,0 L9,4.5 L0,9 z" class="marker-failure" />
          </marker>
          <marker id="arrow-conditional" markerWidth="9" markerHeight="9" refX="8" refY="4.5" orient="auto">
            <path d="M0,0 L9,4.5 L0,9 z" class="marker-conditional" />
          </marker>
        </defs>
        <g v-for="(wire, idx) in edges" :key="'e' + idx">
          <path
            :d="wire.path"
            class="edge"
            :class="edgeClass(wire)"
            :marker-end="markerFor(edgeClass(wire))"
          />
          <text v-if="wire.label" :x="(wire.x1 + wire.x2) / 2" :y="(wire.y1 + wire.y2) / 2 - 6" class="edge-label">
            {{ truncate(wire.label, 30) }}
          </text>
        </g>
        <g
          v-for="node in nodes"
          :key="node.name"
          class="graph-node"
          :class="'st-' + node.state"
          :transform="`translate(${node.x}, ${node.y})`"
        >
          <rect :width="node.width" :height="node.height" rx="9" class="node" />
          <circle cx="14" cy="18" r="4" class="node-dot" />
          <text x="26" y="22" class="node-name">{{ truncate(node.name, 24) }}</text>
          <text x="14" y="45" class="node-meta">{{ truncate(node.meta || node.step.nodeKind || '', 20) }}</text>
          <text :x="node.width - 12" y="45" text-anchor="end" class="node-state">{{ node.state }}</text>
        </g>
      </svg>
    </div>
  </section>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import { useI18n } from 'vue-i18n'
import { layoutGraph, type LayoutEdge, type NodeStateRow } from '../graphLayout'
import type { RunGraph } from '../types'

const props = defineProps<{
  graph: RunGraph | null
  attempts: NodeStateRow[]
  loading: boolean
  error: string
  live?: boolean
  derived?: boolean
}>()

const { t } = useI18n()

const layout = computed(() => layoutGraph(props.graph, props.attempts))
const nodes = computed(() => layout.value.nodes)
const edges = computed(() => layout.value.edges)
const width = computed(() => Math.max(layout.value.width, 720))
const height = computed(() => Math.max(layout.value.height, 180))

const states = computed<Record<string, string>>(() => {
  const map: Record<string, string> = {}
  for (const node of nodes.value) map[node.name] = node.state
  return map
})

function edgeClass(wire: LayoutEdge) {
  const from = states.value[wire.from]
  const to = states.value[wire.to]
  if (wire.kind === 'FAILURE') return 'edge-failure'
  if (to === 'running' || to === 'paused') return 'edge-flow'
  if (from === 'succeeded') return 'edge-done'
  if (wire.kind === 'CONDITIONAL') return 'edge-conditional'
  return 'edge-default'
}

function markerFor(kind: string) {
  if (kind === 'edge-failure') return 'url(#arrow-failure)'
  if (kind === 'edge-flow') return 'url(#arrow-flow)'
  if (kind === 'edge-done') return 'url(#arrow-done)'
  if (kind === 'edge-conditional') return 'url(#arrow-conditional)'
  return 'url(#arrow-default)'
}

function truncate(value: string, max: number) {
  return value.length <= max ? value : value.slice(0, max - 1) + '…'
}
</script>

<style scoped>
.panel {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
  border: 1px solid var(--mc-border-light);
  border-radius: 10px;
  background: var(--mc-bg-elevated);
  overflow: hidden;
}
.graph-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 10px 14px;
  border-bottom: 1px solid var(--mc-border-light);
  flex-wrap: wrap;
}
.legend {
  display: flex;
  align-items: center;
  gap: 14px;
  flex-wrap: wrap;
}
.legend-item {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 11px;
  opacity: 0.8;
}
.dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  display: inline-block;
}
.dot.st-running { background: var(--workflows-state-running-text); }
.dot.st-succeeded { background: var(--workflows-state-succeeded-text); }
.dot.st-failed { background: var(--workflows-state-failed-text); }
.dot.st-pending { background: var(--mc-border); }
.derived-chip {
  font-size: 11px;
  opacity: 0.7;
  border: 1px solid var(--mc-border);
  border-radius: 999px;
  padding: 2px 8px;
  white-space: nowrap;
}
.live-chip {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 11px;
  color: var(--workflows-state-running-text);
}
.live-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: var(--workflows-state-running-text);
  animation: live-blink 1.4s ease-in-out infinite;
}
.panel-error {
  margin: 12px;
  padding: 10px 12px;
  border-radius: 8px;
  font-size: 13px;
  background: var(--workflows-errors-panel-bg);
  border: 1px solid var(--workflows-errors-panel-border);
}
.panel-hint {
  padding: 24px;
  opacity: 0.7;
  font-size: 13px;
}
.graph-scroll {
  flex: 1;
  overflow: auto;
  padding: 12px;
}
.graph-svg {
  display: block;
  max-width: none;
}
.node {
  fill: var(--mc-bg-sunken);
  stroke: var(--mc-border);
  stroke-width: 1.5;
  transition: fill 240ms ease, stroke 240ms ease;
}
.node-dot {
  fill: var(--mc-border);
  transition: fill 240ms ease;
}
.graph-node.st-succeeded .node {
  fill: var(--workflows-state-succeeded-bg);
  stroke: var(--workflows-state-succeeded-text);
}
.graph-node.st-succeeded .node-dot { fill: var(--workflows-state-succeeded-text); }
.graph-node.st-failed .node {
  fill: var(--workflows-state-failed-bg);
  stroke: var(--workflows-state-failed-text);
}
.graph-node.st-failed .node-dot { fill: var(--workflows-state-failed-text); }
.graph-node.st-running .node {
  fill: var(--workflows-state-running-bg);
  stroke: var(--workflows-state-running-text);
  stroke-width: 2;
  animation: node-pulse 1.6s ease-in-out infinite;
}
.graph-node.st-running .node-dot {
  fill: var(--workflows-state-running-text);
  animation: live-blink 1s ease-in-out infinite;
}
.graph-node.st-paused .node {
  fill: var(--workflows-state-paused-bg);
  stroke: var(--workflows-state-paused-text);
}
.graph-node.st-skipped .node,
.graph-node.st-cancelled .node {
  fill: var(--workflows-state-skipped-bg);
  stroke: var(--workflows-state-skipped-text);
  opacity: 0.75;
}
.node-name {
  fill: currentColor;
  font-size: 13px;
  font-weight: 600;
}
.node-meta {
  fill: currentColor;
  font-size: 11px;
  opacity: 0.7;
}
.node-state {
  fill: currentColor;
  font-size: 10px;
  text-transform: uppercase;
  opacity: 0.8;
}
.edge {
  fill: none;
  stroke: var(--mc-border);
  stroke-width: 1.6;
  transition: stroke 240ms ease;
}
.edge-default { stroke: var(--mc-border); }
.edge-done { stroke: var(--workflows-state-succeeded-text); stroke-width: 2; }
.edge-flow {
  stroke: var(--workflows-state-running-text);
  stroke-width: 2.2;
  stroke-dasharray: 7 5;
  animation: edge-flow 0.9s linear infinite;
}
.edge-failure { stroke: var(--mc-danger); stroke-dasharray: 5 4; }
.edge-conditional { stroke: var(--workflows-state-paused-text); stroke-dasharray: 3 3; }
.edge-label {
  fill: currentColor;
  font-size: 10px;
  opacity: 0.7;
}
.marker-default { fill: var(--mc-border); }
.marker-done { fill: var(--workflows-state-succeeded-text); }
.marker-flow { fill: var(--workflows-state-running-text); }
.marker-failure { fill: var(--mc-danger); }
.marker-conditional { fill: var(--workflows-state-paused-text); }

@keyframes node-pulse {
  0%, 100% { filter: drop-shadow(0 0 0 transparent); }
  50% { filter: drop-shadow(0 0 7px var(--workflows-state-running-text)); }
}
@keyframes edge-flow {
  to { stroke-dashoffset: -24; }
}
@keyframes live-blink {
  0%, 100% { opacity: 1; }
  50% { opacity: 0.35; }
}
</style>
