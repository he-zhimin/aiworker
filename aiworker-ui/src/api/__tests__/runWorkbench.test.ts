import { afterEach, describe, expect, it, vi } from 'vitest'

import { http, runWorkbenchApi } from '@/api'

describe('runWorkbenchApi', () => {
  afterEach(() => {
    vi.restoreAllMocks()
  })

  it('reads the run graph snapshot by run id', async () => {
    const get = vi.spyOn(http, 'get').mockResolvedValue({ data: {} } as never)

    await runWorkbenchApi.graph(7)

    expect(get).toHaveBeenCalledWith('/workflows/runs/7/graph')
  })

  it('sends the event cursor and clamps the limit to 500', async () => {
    const get = vi.spyOn(http, 'get').mockResolvedValue({ data: [] } as never)

    await runWorkbenchApi.events(7, 42, 9999)

    expect(get).toHaveBeenCalledWith('/workflows/runs/7/events', {
      params: { afterSeq: 42, limit: 500 },
    })
  })

  it('defaults the event limit to 200', async () => {
    const get = vi.spyOn(http, 'get').mockResolvedValue({ data: [] } as never)

    await runWorkbenchApi.events(7)

    expect(get).toHaveBeenCalledWith('/workflows/runs/7/events', {
      params: { afterSeq: 0, limit: 200 },
    })
  })

  it('lists attempts and checkpoints', async () => {
    const get = vi.spyOn(http, 'get').mockResolvedValue({ data: [] } as never)

    await runWorkbenchApi.attempts(7)
    await runWorkbenchApi.checkpoints(7)

    expect(get).toHaveBeenNthCalledWith(1, '/workflows/runs/7/attempts')
    expect(get).toHaveBeenNthCalledWith(2, '/workflows/runs/7/checkpoints')
  })

  it('creates and restores checkpoints', async () => {
    const post = vi.spyOn(http, 'post').mockResolvedValue({ data: {} } as never)

    await runWorkbenchApi.createCheckpoint(7, 'before rework')
    await runWorkbenchApi.restoreCheckpoint(7, 90)

    expect(post).toHaveBeenNthCalledWith(1, '/workflows/runs/7/checkpoints', { label: 'before rework' })
    expect(post).toHaveBeenNthCalledWith(2, '/workflows/runs/7/checkpoints/90/restore')
  })

  it('browses files and encodes the preview path as a query param', async () => {
    const get = vi.spyOn(http, 'get').mockResolvedValue({ data: {} } as never)

    await runWorkbenchApi.files(7)
    await runWorkbenchApi.files(7, 'src/app')
    await runWorkbenchApi.fileContent(7, 'docs/résumé.txt')

    expect(get).toHaveBeenNthCalledWith(1, '/workflows/runs/7/files', { params: {} })
    expect(get).toHaveBeenNthCalledWith(2, '/workflows/runs/7/files', { params: { path: 'src/app' } })
    expect(get).toHaveBeenNthCalledWith(3, '/workflows/runs/7/files/content', {
      params: { path: 'docs/résumé.txt' },
    })
  })

  it('reads the scm snapshot and runs sandbox terminal commands', async () => {
    const get = vi.spyOn(http, 'get').mockResolvedValue({ data: {} } as never)
    const post = vi.spyOn(http, 'post').mockResolvedValue({ data: {} } as never)

    await runWorkbenchApi.scm(7)
    await runWorkbenchApi.terminal(7, 'ls -la', 30)

    expect(get).toHaveBeenCalledWith('/workflows/runs/7/scm')
    expect(post).toHaveBeenCalledWith('/workflows/runs/7/terminal', {
      command: 'ls -la',
      timeoutSecs: 30,
    })
  })

  it('cancels a run', async () => {
    const post = vi.spyOn(http, 'post').mockResolvedValue({ data: {} } as never)

    await runWorkbenchApi.cancel(7)

    expect(post).toHaveBeenCalledWith('/workflows/runs/7/cancel')
  })
})
