export type MessageLocationResult = 'found' | 'not-found' | 'limit-reached' | 'load-failed'

interface LocateMessageOptions {
  targetId: string
  contains: (messageId: string) => boolean
  loadOlder: () => Promise<'loaded' | 'exhausted' | 'failed' | 'busy'>
  scrollToMessage: (messageId: string) => boolean | void | Promise<unknown>
  maxPages?: number
}

export async function locateMessageInHistory({
  targetId,
  contains,
  loadOlder,
  scrollToMessage,
  maxPages = 5,
}: LocateMessageOptions): Promise<MessageLocationResult> {
  if (contains(targetId)) {
    return await scrollToMessage(targetId) === false ? 'not-found' : 'found'
  }

  for (let page = 0; page < maxPages; page++) {
    const page = await loadOlder()
    if (page !== 'loaded') return page === 'exhausted' ? 'not-found' : 'load-failed'
    if (contains(targetId)) {
      return await scrollToMessage(targetId) === false ? 'not-found' : 'found'
    }
  }

  return 'limit-reached'
}
