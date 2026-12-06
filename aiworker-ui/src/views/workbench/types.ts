/** Immutable DAG snapshot shape returned by GET /workflows/runs/{id}/graph. */
export interface GraphStep {
  name: string
  agentName?: string | null
  nodeKind?: string | null
  mode?: { type?: string } | null
}

export interface GraphEdge {
  from: string
  to: string
  kind?: string | null
  expression?: string | null
}

export interface RunGraph {
  schemaVersion?: string
  steps?: GraphStep[]
  edges?: GraphEdge[]
}
