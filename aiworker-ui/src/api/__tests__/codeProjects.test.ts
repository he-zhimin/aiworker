import { afterEach, describe, expect, it, vi } from 'vitest'

import { businessDomainApi, codeProjectApi, http } from '@/api'

describe('businessDomainApi', () => {
  afterEach(() => {
    vi.restoreAllMocks()
  })

  it('lists business domains', async () => {
    const get = vi.spyOn(http, 'get').mockResolvedValue({ data: [] } as never)

    await businessDomainApi.list()

    expect(get).toHaveBeenCalledWith('/business-domains')
  })

  it('provisions a domain together with its repo configuration', async () => {
    const post = vi.spyOn(http, 'post').mockResolvedValue({ data: {} } as never)
    const body = {
      name: 'Demo',
      slug: 'demo',
      gitRepoUrl: 'https://git.example.com/team/demo.git',
      baseBranch: 'main',
    }

    await businessDomainApi.provision(body)

    expect(post).toHaveBeenCalledWith('/business-domains/provision', body)
  })
})

describe('codeProjectApi', () => {
  afterEach(() => {
    vi.restoreAllMocks()
  })

  it('lists projects of a business domain', async () => {
    const get = vi.spyOn(http, 'get').mockResolvedValue({ data: [] } as never)

    await codeProjectApi.list('42')

    expect(get).toHaveBeenCalledWith('/code-projects', { params: { businessDomainId: '42' } })
  })

  it('creates, updates and deletes projects', async () => {
    const post = vi.spyOn(http, 'post').mockResolvedValue({ data: {} } as never)
    const put = vi.spyOn(http, 'put').mockResolvedValue({ data: {} } as never)
    const del = vi.spyOn(http, 'delete').mockResolvedValue({ data: {} } as never)
    const createBody = { businessDomainId: '42', name: 'Demo', slug: 'default' }
    const patchBody = { buildCommand: 'mvn -B test' }

    await codeProjectApi.create(createBody)
    await codeProjectApi.update('7', patchBody)
    await codeProjectApi.remove('7')

    expect(post).toHaveBeenCalledWith('/code-projects', createBody)
    expect(put).toHaveBeenCalledWith('/code-projects/7', patchBody)
    expect(del).toHaveBeenCalledWith('/code-projects/7')
  })

  it('probes repository connectivity without sending credentials', async () => {
    const post = vi.spyOn(http, 'post').mockResolvedValue({
      data: { ok: true, headCount: 3, message: 'repository reachable' },
    } as never)

    const result = await codeProjectApi.testConnection('7')

    expect(post).toHaveBeenCalledWith('/code-projects/7/test-connection')
    expect(result.data?.ok).toBe(true)
  })
})
