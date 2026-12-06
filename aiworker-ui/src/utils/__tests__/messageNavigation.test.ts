import { describe, expect, it, vi } from 'vitest'
import { locateMessageInHistory } from '../messageNavigation'

const TARGET = '193847283746283746'

describe('locateMessageInHistory', () => {
  it('locates an exact string Snowflake ID in the loaded messages', async () => {
    const loadOlder = vi.fn()
    const scrollToMessage = vi.fn()

    const result = await locateMessageInHistory({
      targetId: TARGET,
      contains: id => id === TARGET,
      loadOlder,
      scrollToMessage,
    })

    expect(result).toBe('found')
    expect(loadOlder).not.toHaveBeenCalled()
    expect(scrollToMessage).toHaveBeenCalledWith(TARGET)
  })

  it('loads older pages until the exact target is found', async () => {
    const loaded = new Set(['newer'])
    const loadOlder = vi.fn(async () => {
      loaded.add(TARGET)
      return 'loaded' as const
    })
    const scrollToMessage = vi.fn()

    const result = await locateMessageInHistory({
      targetId: TARGET,
      contains: id => loaded.has(id),
      loadOlder,
      scrollToMessage,
    })

    expect(result).toBe('found')
    expect(loadOlder).toHaveBeenCalledTimes(1)
    expect(scrollToMessage).toHaveBeenCalledWith(TARGET)
  })

  it('reports an absent target after history is exhausted', async () => {
    const loadOlder = vi.fn()
      .mockResolvedValueOnce('loaded')
      .mockResolvedValueOnce('exhausted')

    const result = await locateMessageInHistory({
      targetId: TARGET,
      contains: () => false,
      loadOlder,
      scrollToMessage: vi.fn(),
    })

    expect(result).toBe('not-found')
    expect(loadOlder).toHaveBeenCalledTimes(2)
  })

  it('stops at the bounded page limit instead of loading indefinitely', async () => {
    const loadOlder = vi.fn(async () => 'loaded' as const)
    const scrollToMessage = vi.fn()

    const result = await locateMessageInHistory({
      targetId: TARGET,
      contains: () => false,
      loadOlder,
      scrollToMessage,
      maxPages: 5,
    })

    expect(result).toBe('limit-reached')
    expect(loadOlder).toHaveBeenCalledTimes(5)
    expect(scrollToMessage).not.toHaveBeenCalled()
  })

  it('reports a load failure without claiming the message was found', async () => {
    const scrollToMessage = vi.fn()

    const result = await locateMessageInHistory({
      targetId: TARGET,
      contains: () => false,
      loadOlder: async () => 'failed' as const,
      scrollToMessage,
    })

    expect(result).toBe('load-failed')
    expect(scrollToMessage).not.toHaveBeenCalled()
  })

  it('does not claim success when the located message cannot be rendered', async () => {
    const result = await locateMessageInHistory({
      targetId: TARGET,
      contains: () => true,
      loadOlder: async () => 'exhausted' as const,
      scrollToMessage: async () => false,
    })

    expect(result).toBe('not-found')
  })

  it('does not match a message whose ID only shares a prefix', async () => {
    const result = await locateMessageInHistory({
      targetId: TARGET,
      contains: id => id === `${TARGET}1`,
      loadOlder: async () => 'exhausted' as const,
      scrollToMessage: vi.fn(),
    })

    expect(result).toBe('not-found')
  })
})
