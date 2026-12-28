// A small, polite lookup queue for game art: at most a few requests at once, one request per title,
// and any failure (offline, no key) is just "no art". Pure and injectable so `node --test` can run it
// (artLookup.test.mjs). Used by the Ready screen's "Your games" step.

const DEFAULT_CONCURRENCY = 2;

/** `lookup(title)` resolves with the art, or null when there is none or the fetch failed. Never rejects. */
export function makeArtLookup<T>(fetcher: (title: string) => Promise<T | null>, concurrency = DEFAULT_CONCURRENCY): (title: string) => Promise<T | null> {
  const cache = new Map<string, Promise<T | null>>();
  const waiting: (() => void)[] = [];
  let running = 0;

  const release = () => {
    running -= 1;
    waiting.shift()?.();
  };

  async function run(title: string): Promise<T | null> {
    if (running >= concurrency) await new Promise<void>((resolve) => waiting.push(resolve));
    running += 1;
    try {
      return await fetcher(title);
    } catch {
      return null;
    } finally {
      release();
    }
  }

  return (title) => {
    const key = title.trim().toLowerCase();
    const known = cache.get(key);
    if (known) return known;
    const started = run(title);
    cache.set(key, started);
    return started;
  };
}
