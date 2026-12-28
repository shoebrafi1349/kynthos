/**
 * Letter highlighting for search results.
 * Splits `title` into slices marked with `hit: true` for matched byte ranges
 * and `hit: false` otherwise.
 */

export type HighlightPart = {
  text: string;
  hit: boolean;
};

export function highlightParts(
  title: string,
  ranges: [number, number][]
): HighlightPart[] {
  if (!title) {
    return [{ hit: false, text: "" }];
  }

  if (!ranges || ranges.length === 0) {
    return [{ hit: false, text: title }];
  }

  // Use UTF-8 byte representation to correctly handle UTF-8 byte offsets
  const encoder = new TextEncoder();
  const decoder = new TextDecoder();
  const bytes = encoder.encode(title);

  // Normalize, bound, filter and sort ranges
  const sorted = ranges
    .map(([s, e]) => [
      Math.max(0, Math.min(s, bytes.length)),
      Math.max(0, Math.min(e, bytes.length)),
    ] as [number, number])
    .filter(([s, e]) => e > s)
    .sort((a, b) => a[0] - b[0] || a[1] - b[1]);

  if (sorted.length === 0) {
    return [{ hit: false, text: title }];
  }

  // Merge overlapping or contiguous ranges
  const merged: [number, number][] = [];
  for (const r of sorted) {
    const last = merged[merged.length - 1];
    if (!last) {
      merged.push([r[0], r[1]]);
    } else if (r[0] <= last[1]) {
      last[1] = Math.max(last[1], r[1]);
    } else {
      merged.push([r[0], r[1]]);
    }
  }

  const parts: HighlightPart[] = [];
  let cursor = 0;

  for (const [start, end] of merged) {
    if (start > cursor) {
      const nonHit = decoder.decode(bytes.subarray(cursor, start));
      if (nonHit) {
        parts.push({ hit: false, text: nonHit });
      }
    }
    const hitText = decoder.decode(bytes.subarray(start, end));
    if (hitText) {
      parts.push({ hit: true, text: hitText });
    }
    cursor = end;
  }

  if (cursor < bytes.length) {
    const remaining = decoder.decode(bytes.subarray(cursor));
    if (remaining) {
      parts.push({ hit: false, text: remaining });
    }
  }

  return parts.length > 0 ? parts : [{ hit: false, text: title }];
}
