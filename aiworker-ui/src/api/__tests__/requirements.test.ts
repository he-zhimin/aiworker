import { afterEach, describe, expect, it, vi } from 'vitest'

import { http, requirementApi } from '@/api'

describe('requirementApi', () => {
  afterEach(() => {
    vi.restoreAllMocks()
  })

  it('lists requirements with an optional status filter', async () => {
    const get = vi.spyOn(http, 'get').mockResolvedValue({ data: [] } as never)

    await requirementApi.list('open')
    await requirementApi.list()

    expect(get).toHaveBeenNthCalledWith(1, '/requirements', { params: { status: 'open' } })
    expect(get).toHaveBeenNthCalledWith(2, '/requirements', { params: {} })
  })

  it('reads and creates requirements', async () => {
    const get = vi.spyOn(http, 'get').mockResolvedValue({ data: {} } as never)
    const post = vi.spyOn(http, 'post').mockResolvedValue({ data: {} } as never)
    const body = { title: 'Ship it', description: 'detail', projectId: 3 }

    await requirementApi.get(9)
    await requirementApi.create(body)

    expect(get).toHaveBeenCalledWith('/requirements/9')
    expect(post).toHaveBeenCalledWith('/requirements', body)
  })

  it('opens, lists and syncs deliveries', async () => {
    const get = vi.spyOn(http, 'get').mockResolvedValue({ data: [] } as never)
    const post = vi.spyOn(http, 'post').mockResolvedValue({ data: {} } as never)
    const delivery = { projectId: 3, sourceBranch: 'feature/x', targetBranch: 'main', title: 'PR' }

    await requirementApi.deliveries(9)
    await requirementApi.openDelivery(9, delivery)
    await requirementApi.syncDeliveries(9)

    expect(get).toHaveBeenCalledWith('/requirements/9/deliveries')
    expect(post).toHaveBeenNthCalledWith(1, '/requirements/9/deliveries', delivery)
    expect(post).toHaveBeenNthCalledWith(2, '/requirements/9/deliveries/sync')
  })

  it('imports github issues and cancels requirements', async () => {
    const post = vi.spyOn(http, 'post').mockResolvedValue({ data: {} } as never)
    const issue = { source: 'github', externalId: '42', title: 'Bug', url: 'https://example/42' }

    await requirementApi.importGithub(issue)
    await requirementApi.cancel(9)

    expect(post).toHaveBeenNthCalledWith(1, '/requirements/imports/github', issue)
    expect(post).toHaveBeenNthCalledWith(2, '/requirements/9/cancel')
  })
})
