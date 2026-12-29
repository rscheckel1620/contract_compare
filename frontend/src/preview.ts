import type { Side } from './types'

export interface TextRange {
  start: number
  end: number
}
export interface NeighborContext {
  prefix?: string
  suffix?: string
}
export interface LocatedText {
  status: 'exact' | 'partial' | 'ambiguous' | 'missing'
  ranges: TextRange[]
  candidates: TextRange[]
  context: boolean
}

// Used only to locate text in rendered originals. These rules never change comparison results.
export function canonicalText(value: string): { text: string; offsets: number[] } {
  let text = ''
  const offsets: number[] = []
  let offset = 0
  for (const character of value) {
    if (!/[\s\u200b\ufeff]/u.test(character)) {
      text += character
      for (let n = 0; n < character.length; n++) offsets.push(offset + n)
    }
    offset += character.length
  }
  offsets.push(value.length)
  return { text, offsets }
}

function occurrences(text: string, needle: string): TextRange[] {
  if (!needle) return []
  const found: TextRange[] = []
  let from = 0
  while (found.length < 100) {
    const start = text.indexOf(needle, from)
    if (start < 0) break
    found.push({ start, end: start + needle.length })
    from = start + 1
  }
  return found
}

function disambiguateWithNeighbors(
  text: string,
  matches: TextRange[],
  neighbors?: NeighborContext,
): TextRange | undefined {
  if (matches.length <= 1 || !neighbors) return undefined
  const prefix = neighbors.prefix ? canonicalText(neighbors.prefix).text : ''
  const suffix = neighbors.suffix ? canonicalText(neighbors.suffix).text : ''
  if (!prefix && !suffix) return undefined

  // 1. Exact immediate prefix / suffix verification (longest unique match wins).
  for (const len of [120, 80, 48, 28, 16]) {
    const pNeedle = prefix.length >= len ? prefix.slice(-len) : prefix
    const sNeedle = suffix.length >= len ? suffix.slice(0, len) : suffix
    if (pNeedle.length >= 12 && sNeedle.length >= 12) {
      const both = matches.filter(
        (m) =>
          m.start >= pNeedle.length &&
          text.slice(m.start - pNeedle.length, m.start) === pNeedle &&
          text.slice(m.end, m.end + sNeedle.length) === sNeedle,
      )
      if (both.length === 1) return both[0]
    }
    if (pNeedle.length >= 12) {
      const byPrefix = matches.filter(
        (m) =>
          m.start >= pNeedle.length && text.slice(m.start - pNeedle.length, m.start) === pNeedle,
      )
      if (byPrefix.length === 1) return byPrefix[0]
    }
    if (sNeedle.length >= 12) {
      const bySuffix = matches.filter((m) => text.slice(m.end, m.end + sNeedle.length) === sNeedle)
      if (bySuffix.length === 1) return bySuffix[0]
    }
  }

  // 2. Footer-tolerant window check: a 1-4 digit PDF page number may sit between the
  // preceding/following row and this passage. Still requires an exact >= 16-char slice match.
  const prefixSlices: string[] = []
  for (const [endSkip, len] of [
    [0, 32],
    [16, 32],
    [32, 32],
    [64, 32],
    [96, 32],
    [128, 32],
  ]) {
    if (prefix.length >= endSkip! + 16) {
      const end = prefix.length - endSkip!
      const start = Math.max(0, end - len!)
      const slice = prefix.slice(start, end)
      if (slice.length >= 16) prefixSlices.push(slice)
    }
  }
  for (const slice of prefixSlices) {
    const hits = matches.filter((m) => {
      const win = text.slice(Math.max(0, m.start - 260), m.start)
      return win.includes(slice)
    })
    if (hits.length === 1) return hits[0]
  }

  const suffixSlices: string[] = []
  for (const [startSkip, len] of [
    [0, 32],
    [16, 32],
    [32, 32],
    [64, 32],
    [96, 32],
    [128, 32],
  ]) {
    if (suffix.length >= startSkip! + 16) {
      const slice = suffix.slice(startSkip!, startSkip! + len!)
      if (slice.length >= 16) suffixSlices.push(slice)
    }
  }
  for (const slice of suffixSlices) {
    const hits = matches.filter((m) => {
      const win = text.slice(m.end, Math.min(text.length, m.end + 260))
      return win.includes(slice)
    })
    if (hits.length === 1) return hits[0]
  }

  return undefined
}

function unique(
  text: string,
  matches: TextRange[],
  preferred: TextRange[],
  neighbors?: NeighborContext,
): TextRange | undefined {
  if (matches.length === 1) return matches[0]
  const near = matches.filter((match) =>
    preferred.some((p) => match.start < p.end && match.end > p.start),
  )
  if (near.length === 1) return near[0]
  return disambiguateWithNeighbors(text, near.length > 1 ? near : matches, neighbors)
}

export function locateText(
  text: string,
  side: Side,
  preferred: TextRange[] = [],
  contextAnchors: number[] = [],
  neighbors?: NeighborContext,
): LocatedText {
  const target = canonicalText(side.text).text
  const changed: TextRange[] = []
  let offset = 0
  for (const span of side.spans) {
    const length = canonicalText(span.text).text.length
    if (span.kind !== 'EQUAL' && length) changed.push({ start: offset, end: offset + length })
    offset += length
  }
  const context = changed.length === 0
  const gapPositions =
    context && contextAnchors.length
      ? [
          ...new Set(
            contextAnchors.map(
              (anchor) =>
                canonicalText(Array.from(side.text).slice(0, anchor).join('')).text.length,
            ),
          ),
        ]
      : []

  const all = occurrences(text, target)
  const full = unique(text, all, preferred, neighbors)

  // Gap-only mode: this side has no added/deleted characters; mark only the exact gap
  // point(s) where the opposite side has deletions or insertions, never highlighting unrelated text.
  if (gapPositions.length) {
    if (full) {
      return {
        status: 'exact',
        context: true,
        candidates: [],
        ranges: gapPositions.map((pos) => ({ start: full.start + pos, end: full.start + pos })),
      }
    }
    if (all.length > 1) {
      const firstGap = gapPositions[0]!
      return {
        status: 'ambiguous',
        context: true,
        ranges: [],
        candidates: all
          .slice(0, 20)
          .map((m) => ({ start: m.start + firstGap, end: m.start + firstGap })),
      }
    }
    const ranges: TextRange[] = []
    const candidates: TextRange[] = []
    let missed = 0
    for (const pos of gapPositions) {
      let found = false
      for (const [before, after] of [
        [18, 18],
        [8, 24],
        [24, 8],
        [32, 0],
        [0, 32],
        [20, 0],
        [0, 20],
        [12, 0],
        [0, 12],
      ]) {
        const from = Math.max(0, pos - before!)
        const to = Math.min(target.length, pos + after!)
        if (to - from < 12) continue
        const matches = occurrences(text, target.slice(from, to))
        const match = unique(text, matches, preferred, neighbors)
        if (match) {
          const gapAt = match.start + (pos - from)
          ranges.push({ start: gapAt, end: gapAt })
          found = true
          break
        }
        if (matches.length > 1 && candidates.length < 20) {
          candidates.push(
            ...matches
              .slice(0, 20 - candidates.length)
              .map((m) => ({ start: m.start + (pos - from), end: m.start + (pos - from) })),
          )
        }
      }
      if (!found) missed++
    }
    return {
      status: ranges.length
        ? missed
          ? 'partial'
          : 'exact'
        : candidates.length
          ? 'ambiguous'
          : 'missing',
      context: true,
      ranges,
      candidates,
    }
  }

  const desired = context ? [{ start: 0, end: target.length }] : changed
  if (full)
    return {
      status: 'exact',
      context,
      candidates: [],
      ranges: desired.map((range) => ({
        start: full.start + range.start,
        end: full.start + range.end,
      })),
    }
  if (all.length > 1)
    return { status: 'ambiguous', context, ranges: [], candidates: all.slice(0, 20) }
  const ranges: TextRange[] = []
  const candidates: TextRange[] = []
  let missed = 0
  // A page footer or a renderer-specific glyph can interrupt an otherwise exact passage.
  // Match each changed piece with surrounding text; never search a bare digit or guess a match.
  for (const range of desired) {
    for (let start = range.start; start < range.end; start += 32) {
      const end = Math.min(range.end, start + 32)
      let found = false
      for (const [before, after] of [
        [18, 18],
        [8, 24],
        [24, 8],
        [0, 32],
        [32, 0],
        [16, 0],
        [0, 16],
        [12, 0],
        [0, 12],
        [4, 4],
        [0, 0],
      ]) {
        const from = Math.max(0, start - before!)
        const to = Math.min(target.length, end + after!)
        if (to - from < 12) continue
        const matches = occurrences(text, target.slice(from, to))
        const match = unique(text, matches, preferred, neighbors)
        if (match) {
          ranges.push({ start: match.start + start - from, end: match.start + end - from })
          found = true
          break
        }
        if (matches.length > 1 && candidates.length < 20)
          candidates.push(...matches.slice(0, 20 - candidates.length))
      }
      if (!found) missed++
    }
  }
  return {
    status: ranges.length
      ? missed
        ? 'partial'
        : 'exact'
      : candidates.length
        ? 'ambiguous'
        : 'missing',
    context,
    ranges,
    candidates,
  }
}

export interface PdfTextToken extends TextRange {
  page: number
  box: [number, number, number, number]
}

// PDF font ascent/descent are not necessarily fractions of one em. Some CJK
// fonts report ascent > 1; using it directly lifts the box above the glyphs.
export function fontAscentRatio(ascent?: number, descent?: number): number {
  if (Number.isFinite(ascent) && Number.isFinite(descent) && ascent! > 0 && descent! <= 0) {
    return ascent! / (ascent! - descent!)
  }
  return Number.isFinite(ascent) && ascent! > 0 && ascent! < 1 ? ascent! : 0.85
}
export interface PageMark {
  page: number
  box: [number, number, number, number]
  kind?: 'highlight' | 'caret'
}

export function pageMarks(tokens: PdfTextToken[], ranges: TextRange[]): PageMark[] {
  const marks: PageMark[] = []
  for (const range of ranges) {
    if (range.start === range.end) {
      const pos = range.start
      // Prefer the token ending at/containing `pos` so the caret sits right after the preceding
      // character; fall back to the token starting at `pos` (e.g. gap at start of document).
      const token =
        tokens.find((t) => t.start < pos && pos <= t.end) ??
        tokens.find((t) => t.start <= pos && pos < t.end)
      if (!token) continue
      const [x, y, width, height] = token.box
      const length = Math.max(1, token.end - token.start)
      const edgeX = x + (width * (pos - token.start)) / length
      const caretWidth = 0.004
      marks.push({
        page: token.page,
        kind: 'caret',
        box: [
          Math.max(0, Math.min(1 - caretWidth, edgeX - caretWidth / 2)),
          y,
          caretWidth,
          height,
        ],
      })
      continue
    }
    for (const token of tokens) {
      const start = Math.max(token.start, range.start),
        end = Math.min(token.end, range.end)
      if (start >= end) continue
      const [x, y, width, height] = token.box
      const length = token.end - token.start
      marks.push({
        page: token.page,
        kind: 'highlight',
        box: [
          x + (width * (start - token.start)) / length,
          y,
          Math.max(0.002, (width * (end - start)) / length),
          height,
        ],
      })
    }
  }
  return marks
}
