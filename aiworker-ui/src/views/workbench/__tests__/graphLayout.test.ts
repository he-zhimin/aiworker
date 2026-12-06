import { describe, expect, it } from 'vitest'

import type { WorkflowRunStep } from '@/api'
import type { GraphEdge, GraphStep } from '../types'
import {
  fallbackGraphFromSteps,
  latestAttemptStates,
  layoutGraph,
  statesFromRunSteps,
} from '../graphLayout'

function step(name: string): GraphStep {
  return { name, nodeKind: 'agent', mode: { type: 'sequential' }, agentName: `${name}-agent` }
}

function edge(from: string, to: string, kind = 'SUCCESS'): GraphEdge {
  return { from, to, kind }
}

function runStep(overrides: Partial<WorkflowRunStep> & { stepName: string; stepIndex: number }): WorkflowRunStep {
  return {
    id: overrides.stepIndex,
    runId: 1,
    state: 'succeeded',
    ...overrides,
  } as WorkflowRunStep
}

describe('layoutGraph', () => {
  it('lays a legacy linear workflow out left to right with implicit edges', () => {
    const layout = layoutGraph({
      steps: [step('a'), step('b'), step('c')],
      edges: [],
    })

    expect(layout.nodes.map((n) => n.name)).toEqual(['a', 'b', 'c'])
    expect(layout.nodes[0].x).toBeLessThan(layout.nodes[1].x)
    expect(layout.nodes[1].x).toBeLessThan(layout.nodes[2].x)
    expect(layout.edges).toHaveLength(2)
    expect(layout.width).toBeGreaterThan(0)
    expect(layout.height).toBeGreaterThan(0)
  })

  it('puts parallel branches in the same column and merges them later', () => {
    const layout = layoutGraph({
      steps: [step('a'), step('b'), step('c'), step('d')],
      edges: [edge('a', 'b'), edge('a', 'c'), edge('b', 'd'), edge('c', 'd')],
    })

    const byName = Object.fromEntries(layout.nodes.map((n) => [n.name, n]))
    expect(byName.b.x).toBe(byName.c.x)
    expect(byName.b.y).not.toBe(byName.c.y)
    expect(byName.a.x).toBeLessThan(byName.b.x)
    expect(byName.b.x).toBeLessThan(byName.d.x)
  })

  it('connects each edge from the right side of its source to the left side of its target', () => {
    const layout = layoutGraph({
      steps: [step('a'), step('b')],
      edges: [edge('a', 'b')],
    })

    const a = layout.nodes.find((n) => n.name === 'a')!
    const b = layout.nodes.find((n) => n.name === 'b')!
    const wire = layout.edges[0]
    expect(wire.x1).toBe(a.x + a.width)
    expect(wire.y1).toBe(a.y + a.height / 2)
    expect(wire.x2).toBe(b.x)
    expect(wire.y2).toBe(b.y + b.height / 2)
    expect(wire.path).toContain('C')
  })

  it('ignores edges that reference unknown steps', () => {
    const layout = layoutGraph({
      steps: [step('a'), step('b')],
      edges: [edge('a', 'ghost'), edge('ghost', 'b')],
    })

    expect(layout.nodes).toHaveLength(2)
    expect(layout.edges).toHaveLength(0)
  })

  it('terminates on a cycle and still places every node', () => {
    const layout = layoutGraph({
      steps: [step('a'), step('b')],
      edges: [edge('a', 'b'), edge('b', 'a')],
    })

    expect(layout.nodes.map((n) => n.name).sort()).toEqual(['a', 'b'])
    expect(layout.edges).toHaveLength(2)
    expect(Number.isFinite(layout.width)).toBe(true)
  })

  it('returns an empty scene without steps', () => {
    const layout = layoutGraph({ steps: [], edges: [] })

    expect(layout.nodes).toEqual([])
    expect(layout.edges).toEqual([])
  })
})

describe('latestAttemptStates', () => {
  it('keeps the highest attempt and rework number per node', () => {
    const states = latestAttemptStates([
      { nodeName: 'a', attemptNo: 1, reworkNo: 0, state: 'failed' },
      { nodeName: 'a', attemptNo: 1, reworkNo: 1, state: 'running' },
      { nodeName: 'b', attemptNo: 2, reworkNo: 0, state: 'succeeded' },
      { nodeName: '', attemptNo: 9, reworkNo: 9, state: 'failed' },
    ] as never)

    expect(states).toEqual({ a: 'running', b: 'succeeded' })
  })

  it('falls back to the latest row when attempt numbers tie', () => {
    const states = latestAttemptStates([
      { nodeName: 'a', attemptNo: 1, reworkNo: 0, state: 'running', createdAt: '2026-12-04T10:00:00' },
      { nodeName: 'a', attemptNo: 1, reworkNo: 0, state: 'succeeded', createdAt: '2026-12-04T10:05:00' },
    ] as never)

    expect(states.a).toBe('succeeded')
  })
})

describe('legacy run fallback graph', () => {
  it('builds a linear graph from recorded run steps', () => {
    const graph = fallbackGraphFromSteps([
      runStep({ stepName: 'requirement', stepIndex: 0 }),
      runStep({ stepName: 'design', stepIndex: 1 }),
      runStep({ stepName: 'coding', stepIndex: 2 }),
    ])

    expect(graph?.steps?.map((s) => s.name)).toEqual(['requirement', 'design', 'coding'])
    const layout = layoutGraph(graph, [])
    expect(layout.nodes).toHaveLength(3)
    expect(layout.edges).toHaveLength(2)
  })

  it('keeps one node per step name across loop iterations', () => {
    const graph = fallbackGraphFromSteps([
      runStep({ stepName: 'a', stepIndex: 0 }),
      runStep({ stepName: 'loop', stepIndex: 1, iterationIndex: 0 }),
      runStep({ stepName: 'loop', stepIndex: 1, iterationIndex: 1 }),
      runStep({ stepName: 'b', stepIndex: 2 }),
    ])

    expect(graph?.steps?.map((s) => s.name)).toEqual(['a', 'loop', 'b'])
  })

  it('orders steps by step index even when rows arrive unsorted', () => {
    const graph = fallbackGraphFromSteps([
      runStep({ stepName: 'b', stepIndex: 2 }),
      runStep({ stepName: 'a', stepIndex: 0 }),
    ])

    expect(graph?.steps?.map((s) => s.name)).toEqual(['a', 'b'])
  })

  it('returns null when no step carries a name', () => {
    expect(fallbackGraphFromSteps([])).toBeNull()
    expect(fallbackGraphFromSteps([{ ...runStep({ stepName: '', stepIndex: 0 }) }])).toBeNull()
  })

  it('derives node states from the latest iteration of each step', () => {
    const states = statesFromRunSteps([
      runStep({ stepName: 'a', stepIndex: 0, state: 'succeeded' }),
      runStep({ stepName: 'loop', stepIndex: 1, iterationIndex: 0, state: 'succeeded' }),
      runStep({ stepName: 'loop', stepIndex: 1, iterationIndex: 1, state: 'failed' }),
    ])

    expect(latestAttemptStates(states)).toEqual({ a: 'succeeded', loop: 'failed' })
    const layout = layoutGraph(fallbackGraphFromSteps([
      runStep({ stepName: 'a', stepIndex: 0 }),
      runStep({ stepName: 'loop', stepIndex: 1 }),
    ]), states)
    expect(layout.nodes.map((n) => n.state)).toEqual(['succeeded', 'failed'])
  })
})
