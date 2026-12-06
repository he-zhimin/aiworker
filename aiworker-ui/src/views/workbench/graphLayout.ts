import type { WorkflowRunStep } from '@/api'
import type { GraphEdge, GraphStep, RunGraph } from './types'

export const NODE_W = 208
export const NODE_H = 66
export const H_GAP = 96
export const V_GAP = 30
const PAD = 24

export interface LayoutNode {
  name: string
  x: number
  y: number
  width: number
  height: number
  depth: number
  state: string
  meta: string
  step: GraphStep
}

export interface LayoutEdge {
  from: string
  to: string
  kind: string
  label: string
  path: string
  x1: number
  y1: number
  x2: number
  y2: number
}

export interface GraphLayout {
  width: number
  height: number
  nodes: LayoutNode[]
  edges: LayoutEdge[]
}

export interface NodeStateRow {
  nodeName?: string | null
  attemptNo?: number | null
  reworkNo?: number | null
  state?: string | null
  createdAt?: string | null
}

/** Highest attempt/rework wins; later rows win exact ties so the newest state is shown. */
export function latestAttemptStates(attempts: NodeStateRow[]): Record<string, string> {
  const best = new Map<string, NodeStateRow>()
  for (const row of attempts) {
    const name = row.nodeName
    if (!name || !row.state) continue
    const current = best.get(name)
    if (!current) {
      best.set(name, row)
      continue
    }
    const attemptDelta = Number(row.attemptNo ?? 0) - Number(current.attemptNo ?? 0)
    const reworkDelta = Number(row.reworkNo ?? 0) - Number(current.reworkNo ?? 0)
    if (attemptDelta > 0 || (attemptDelta === 0 && reworkDelta > 0)) {
      best.set(name, row)
      continue
    }
    if (attemptDelta === 0 && reworkDelta === 0) {
      const next = row.createdAt ?? ''
      const prev = current.createdAt ?? ''
      if (next >= prev) best.set(name, row)
    }
  }
  const states: Record<string, string> = {}
  for (const [name, row] of best) states[name] = String(row.state)
  return states
}

/**
 * Legacy (v1) runs have no DAG snapshot; their execution is linear, so the
 * recorded run steps are enough to reconstruct a graph. Repeated rows for the
 * same step name (loop iterations) collapse into a single node.
 */
export function fallbackGraphFromSteps(steps: WorkflowRunStep[] | null | undefined): RunGraph | null {
  const ordered = [...(steps ?? [])].sort((a, b) => Number(a.stepIndex ?? 0) - Number(b.stepIndex ?? 0))
  const names: string[] = []
  const seen = new Set<string>()
  for (const row of ordered) {
    const name = row.stepName?.trim()
    if (!name || seen.has(name)) continue
    seen.add(name)
    names.push(name)
  }
  if (!names.length) return null
  return {
    schemaVersion: '1.0',
    steps: names.map((name) => ({ name, nodeKind: 'agent' })),
    edges: [],
  }
}

/** Node-state rows reconstructed from run steps, newest iteration of each step last. */
export function statesFromRunSteps(steps: WorkflowRunStep[] | null | undefined): NodeStateRow[] {
  return (steps ?? [])
    .filter((row) => !!row.stepName)
    .map((row) => ({
      nodeName: row.stepName,
      attemptNo: Number(row.stepIndex ?? 0),
      reworkNo: Number(row.iterationIndex ?? 0),
      state: row.state,
      createdAt: row.completedAt ?? row.startedAt ?? null,
    }))
}

function resolveEdges(steps: GraphStep[], edges: GraphEdge[]): GraphEdge[] {
  if (steps.length < 2) return []
  if (edges.length > 0) return edges
  return steps.slice(1).map((step, index) => ({
    from: steps[index].name,
    to: step.name,
    kind: 'SUCCESS',
  }))
}

function computeDepths(names: string[], edges: GraphEdge[]): Map<string, number> {
  const order = new Map(names.map((name, index) => [name, index]))
  const outgoing = new Map<string, string[]>()
  const indegree = new Map<string, number>()
  for (const name of names) {
    outgoing.set(name, [])
    indegree.set(name, 0)
  }
  for (const edge of edges) {
    if (!order.has(edge.from) || !order.has(edge.to)) continue
    outgoing.get(edge.from)!.push(edge.to)
    indegree.set(edge.to, (indegree.get(edge.to) ?? 0) + 1)
  }

  const depth = new Map(names.map((name) => [name, 0]))
  const ready = names.filter((name) => (indegree.get(name) ?? 0) === 0)
  ready.sort((a, b) => (order.get(a) ?? 0) - (order.get(b) ?? 0))
  const visited = new Set<string>()

  while (ready.length) {
    const name = ready.shift()!
    visited.add(name)
    for (const next of outgoing.get(name) ?? []) {
      depth.set(next, Math.max(depth.get(next) ?? 0, (depth.get(name) ?? 0) + 1))
      const left = (indegree.get(next) ?? 1) - 1
      indegree.set(next, left)
      if (left === 0) {
        ready.push(next)
        ready.sort((a, b) => (order.get(a) ?? 0) - (order.get(b) ?? 0))
      }
    }
  }

  // Cycles cannot be topologically sorted; keep their nodes visible in the first column.
  for (const name of names) {
    if (!visited.has(name)) depth.set(name, 0)
  }
  return depth
}

export function layoutGraph(graph: RunGraph | null | undefined, attempts: NodeStateRow[] = []): GraphLayout {
  const steps = graph?.steps ?? []
  if (!steps.length) return { width: 0, height: 0, nodes: [], edges: [] }

  const names = steps.map((step) => step.name)
  const edges = resolveEdges(steps, graph?.edges ?? []).filter(
    (edge) => names.includes(edge.from) && names.includes(edge.to),
  )
  const depths = computeDepths(names, edges)
  const states = latestAttemptStates(attempts)

  const layers = new Map<number, GraphStep[]>()
  for (const step of steps) {
    const depth = depths.get(step.name) ?? 0
    const layer = layers.get(depth) ?? []
    layer.push(step)
    layers.set(depth, layer)
  }
  const maxRows = Math.max(...Array.from(layers.values(), (layer) => layer.length))
  const maxDepth = Math.max(...Array.from(layers.keys()))

  const nodes: LayoutNode[] = []
  const byName = new Map<string, LayoutNode>()
  for (const [depth, layer] of Array.from(layers.entries()).sort((a, b) => a[0] - b[0])) {
    const offset = ((maxRows - layer.length) * (NODE_H + V_GAP)) / 2
    layer.forEach((step, index) => {
      const node: LayoutNode = {
        name: step.name,
        x: PAD + depth * (NODE_W + H_GAP),
        y: PAD + offset + index * (NODE_H + V_GAP),
        width: NODE_W,
        height: NODE_H,
        depth,
        state: states[step.name] || 'pending',
        meta: [step.nodeKind, step.mode?.type, step.agentName].filter(Boolean).join(' · '),
        step,
      }
      nodes.push(node)
      byName.set(node.name, node)
    })
  }

  const wires: LayoutEdge[] = []
  for (const edge of edges) {
    const from = byName.get(edge.from)
    const to = byName.get(edge.to)
    if (!from || !to) continue
    const x1 = from.x + from.width
    const y1 = from.y + from.height / 2
    const x2 = to.x
    const y2 = to.y + to.height / 2
    const curve = Math.max(40, Math.abs(x2 - x1) / 2)
    wires.push({
      from: edge.from,
      to: edge.to,
      kind: (edge.kind || 'SUCCESS').toUpperCase(),
      label: edge.expression || '',
      path: `M ${x1} ${y1} C ${x1 + curve} ${y1}, ${x2 - curve} ${y2}, ${x2} ${y2}`,
      x1,
      y1,
      x2,
      y2,
    })
  }

  return {
    width: PAD * 2 + (maxDepth + 1) * NODE_W + maxDepth * H_GAP,
    height: PAD * 2 + maxRows * NODE_H + Math.max(0, maxRows - 1) * V_GAP,
    nodes,
    edges: wires,
  }
}
