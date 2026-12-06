import { afterEach, describe, expect, it, vi } from 'vitest'

import { http, notificationApi } from '@/api'

describe('notificationApi inbox', () => {
  afterEach(() => {
    vi.restoreAllMocks()
  })

  it('lists notifications with status and paging params', async () => {
    const get = vi.spyOn(http, 'get').mockResolvedValue({ data: [] } as never)

    await notificationApi.list('unread', 20, 40)
    await notificationApi.list()

    expect(get).toHaveBeenNthCalledWith(1, '/notifications', {
      params: { status: 'unread', limit: 20, offset: 40 },
    })
    expect(get).toHaveBeenNthCalledWith(2, '/notifications', {
      params: { limit: 50, offset: 0 },
    })
  })

  it('reads the unread count', async () => {
    const get = vi.spyOn(http, 'get').mockResolvedValue({ data: { count: 3 } } as never)

    await notificationApi.unreadCount()

    expect(get).toHaveBeenCalledWith('/notifications/unread-count')
  })

  it('marks one/all notifications read and dismisses one', async () => {
    const post = vi.spyOn(http, 'post').mockResolvedValue({ data: {} } as never)

    await notificationApi.markRead(5)
    await notificationApi.markAllRead()
    await notificationApi.dismiss(5)

    expect(post).toHaveBeenNthCalledWith(1, '/notifications/5/read')
    expect(post).toHaveBeenNthCalledWith(2, '/notifications/read-all')
    expect(post).toHaveBeenNthCalledWith(3, '/notifications/5/dismiss')
  })

  it('reads and upserts delivery preferences', async () => {
    const get = vi.spyOn(http, 'get').mockResolvedValue({ data: [] } as never)
    const put = vi.spyOn(http, 'put').mockResolvedValue({ data: {} } as never)

    await notificationApi.preferences()
    await notificationApi.savePreference('workflow_run_failed', true, 'off')

    expect(get).toHaveBeenCalledWith('/notifications/preferences')
    expect(put).toHaveBeenCalledWith('/notifications/preferences', {
      category: 'workflow_run_failed',
      muted: true,
      digestMode: 'off',
    })
  })

  it('keeps the aggregate summary endpoint', async () => {
    const get = vi.spyOn(http, 'get').mockResolvedValue({ data: {} } as never)

    await notificationApi.summary()

    expect(get).toHaveBeenCalledWith('/notifications/summary')
  })
})
