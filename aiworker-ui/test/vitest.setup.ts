// Vitest 4's DOM environments (happy-dom 20 / jsdom 31) do not expose Web
// Storage: `'localStorage' in window` is true but the getter yields undefined,
// so any module that reads it during import (api/index.ts, useChat, …) throws.
// Provide a spec-shaped in-memory Storage so those code paths run unmodified.

class MemoryStorage implements Storage {
  private store = new Map<string, string>()

  get length(): number {
    return this.store.size
  }

  key(index: number): string | null {
    return Array.from(this.store.keys())[index] ?? null
  }

  getItem(key: string): string | null {
    return this.store.has(key) ? this.store.get(key)! : null
  }

  setItem(key: string, value: string): void {
    this.store.set(String(key), String(value))
  }

  removeItem(key: string): void {
    this.store.delete(key)
  }

  clear(): void {
    this.store.clear()
  }
}

function install(name: 'localStorage' | 'sessionStorage'): void {
  try {
    if ((globalThis as Record<string, unknown>)[name]) return
    Object.defineProperty(globalThis, name, {
      value: new MemoryStorage(),
      configurable: true,
      writable: false,
    })
  } catch {
    // Environment defines a non-configurable accessor — leave it alone.
  }
}

install('localStorage')
install('sessionStorage')