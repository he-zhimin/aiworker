// @vitest-environment happy-dom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { createApp, h, nextTick } from 'vue'
import AuditLogs from '../index.vue'

const mocks = vi.hoisted(() => ({
  listAuditLogs: vi.fn(),
  getGuardConfig: vi.fn(),
  updateGuardConfig: vi.fn(),
  getAuditStats: vi.fn(),
  push: vi.fn(),
}))

vi.mock('@/api', () => ({
  securityApi: {
    listAuditLogs: mocks.listAuditLogs,
    getGuardConfig: mocks.getGuardConfig,
    updateGuardConfig: mocks.updateGuardConfig,
    getAuditStats: mocks.getAuditStats,
  },
}))
vi.mock('vue-router', () => ({ useRouter: () => ({ push: mocks.push }) }))
vi.mock('vue-i18n', () => ({ useI18n: () => ({ t: (key: string) => key }) }))

const provenance = {
  userMessageId: '193847283746283746',
  runId: 'run-1',
  traceId: 'trace-1',
  toolCallId: 'tool-call-1',
  pendingId: 'pending-1',
}

let app: ReturnType<typeof createApp> | undefined

beforeEach(() => {
  mocks.getGuardConfig.mockResolvedValue({ data: {} })
  mocks.getAuditStats.mockResolvedValue({ data: {} })
  mocks.push.mockClear()
})

afterEach(() => {
  app?.unmount()
  app = undefined
  document.body.innerHTML = ''
})

async function renderLog(overrides: Record<string, unknown>) {
  mocks.listAuditLogs.mockResolvedValue({
    data: {
      records: [{
        id: 'log-1',
        toolName: 'read_file',
        decision: 'NEEDS_APPROVAL',
        createTime: '2026-12-02T10:00:00Z',
        ...overrides,
      }],
      total: 1,
    },
  })
  app = createApp({
    setup: () => () => h(AuditLogs),
  })
  app.config.globalProperties.$t = (key: string) => key
  app.mount(document.body)
  await nextTick()
  await nextTick()
  await nextTick()
  const expand = document.querySelector('[title="security.audit.expandFindings"]') as HTMLButtonElement | null
  expand?.click()
  await nextTick()
}

describe('Security AuditLogs provenance', () => {
  it('displays provenance IDs and navigates to the exact triggering message', async () => {
    await renderLog({
      agentId: '7',
      conversationId: 'conv-1',
      autoApproveOutcome: 'AUTO_GRANT',
      ...provenance,
    })

    for (const id of Object.values(provenance)) {
      expect(document.body.textContent).toContain(id)
    }

    const link = document.querySelector('[data-testid="view-triggering-message"]') as HTMLButtonElement
    expect(link).not.toBeNull()
    link.click()
    expect(mocks.push).toHaveBeenCalledWith({
      name: 'Chat',
      query: {
        agentId: '7',
        conversationId: 'conv-1',
        messageId: '193847283746283746',
      },
    })
  })

  it('shows an explicit historical state and no message link when userMessageId is null', async () => {
    await renderLog({
      agentId: '7',
      conversationId: 'conv-1',
      ...provenance,
      userMessageId: null,
    })

    expect(document.querySelector('[data-testid="view-triggering-message"]')).toBeNull()
    expect(document.body.textContent).toContain('security.audit.historicalRecord')
    expect(document.body.textContent).toContain('run-1')
    expect(document.body.textContent).toContain('tool-call-1')
  })

  it('marks records without any provenance as historical', async () => {
    await renderLog({})

    expect(document.querySelector('[data-testid="view-triggering-message"]')).toBeNull()
    expect(document.body.textContent).toContain('security.audit.historicalRecord')
  })

  it('does not offer navigation when a required conversation parameter is missing', async () => {
    await renderLog({ agentId: '7', ...provenance })

    expect(document.querySelector('[data-testid="view-triggering-message"]')).toBeNull()
    expect(document.body.textContent).toContain('193847283746283746')
  })
})
