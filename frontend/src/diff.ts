import type { CompareOptionPayload, Result, Row, Side, Span, Task } from './types'
import type { TaskReviewMap } from './reviewStore'

export type DisplaySpan = {
  kind: Span['kind']
  text: string
}

export type DisplayItem =
  | { kind: 'row'; key: string; row: Row; changeIndex: number }
  | {
      kind: 'fold'
      key: string
      hiddenRowIds: number[]
      hiddenCount: number
      charCount: number
      beforeChangeId: number | null
      afterChangeId: number | null
    }

export interface FindMatch {
  rowId: number
  side: 'left' | 'right'
  localIndex: number
}

export interface MovedHint {
  pairRowId: number
  similarity: number
}

export function filterRows(rows: Row[], onlyChanges: boolean, search: string, contextRadius = 0) {
  const query = search.trim().toLocaleLowerCase()
  const context = new Set<number>()
  if (onlyChanges && contextRadius > 0) {
    rows.forEach((row, index) => {
      if (row.type !== 'EQUAL') {
        for (
          let neighbor = Math.max(0, index - contextRadius);
          neighbor <= Math.min(rows.length - 1, index + contextRadius);
          neighbor++
        )
          context.add(neighbor)
      }
    })
  }
  return rows.filter(
    (row, index) =>
      (!onlyChanges || row.type !== 'EQUAL' || context.has(index)) &&
      (!query ||
        [row.left?.text, row.right?.text, row.left?.originalText, row.right?.originalText].some(
          (t) => t?.toLocaleLowerCase().includes(query),
        )),
  )
}

export const typeLabels: Record<Row['type'], string> = {
  EQUAL: '未变化',
  INSERT: '新增',
  DELETE: '删除',
  REPLACE: '修改',
}

/**
 * Projects normalized diff spans onto `side.originalText` via `side.originalOffsets`,
 * restoring original paragraph/line breaks without altering diff detection or highlights.
 */
export function mapSpansToDisplay(side: Side, preserveParagraphs: boolean): DisplaySpan[] {
  if (
    !preserveParagraphs ||
    !side.originalText ||
    !side.originalOffsets ||
    side.originalOffsets.length < 2
  ) {
    return side.spans.map((span) => ({ kind: span.kind, text: span.text }))
  }
  const normalizedLen = Array.from(side.text).length
  if (side.originalOffsets.length !== normalizedLen + 1) {
    return side.spans.map((span) => ({ kind: span.kind, text: span.text }))
  }
  const rawChars = Array.from(side.originalText)
  const offsets = side.originalOffsets
  const out: DisplaySpan[] = []
  const push = (kind: Span['kind'], from: number, to: number) => {
    const start = Math.max(0, Math.min(rawChars.length, from))
    const end = Math.max(start, Math.min(rawChars.length, to))
    if (end <= start) return
    const text = rawChars.slice(start, end).join('')
    const last = out[out.length - 1]
    if (last && last.kind === kind) last.text += text
    else out.push({ kind, text })
  }

  let rawCursor = 0
  let normCursor = 0
  for (const span of side.spans) {
    const len = Array.from(span.text).length
    const normStart = normCursor
    const normEnd = Math.min(normalizedLen, normCursor + len)
    normCursor = normEnd
    if (normEnd <= normStart) continue

    if (span.kind === 'EQUAL') {
      const targetRawEnd = offsets[normEnd] ?? rawChars.length
      push('EQUAL', rawCursor, targetRawEnd)
      rawCursor = Math.max(rawCursor, targetRawEnd)
    } else {
      const rawStart = offsets[normStart] ?? rawCursor
      if (rawStart > rawCursor) {
        push('EQUAL', rawCursor, rawStart)
        rawCursor = rawStart
      }
      // End tightly after the last changed codepoint so a following paragraph break
      // between this edit and the next EQUAL span stays neutral instead of tinted.
      const lastChangedOffset = offsets[normEnd - 1] ?? rawStart
      const tightRawEnd = Math.max(rawStart + 1, lastChangedOffset + 1)
      push(span.kind, rawStart, tightRawEnd)
      rawCursor = Math.max(rawCursor, tightRawEnd)
    }
  }
  if (rawCursor < rawChars.length) {
    push('EQUAL', rawCursor, rawChars.length)
  }
  return out
}

export function displayTextForSide(side: Side | null, preserveParagraphs: boolean): string {
  if (!side) return ''
  if (
    preserveParagraphs &&
    side.originalText &&
    side.originalOffsets &&
    side.originalOffsets.length === Array.from(side.text).length + 1
  ) {
    return side.originalText
  }
  return side.text
}

export function rowMatchesQuery(row: Row, query: string, preserveParagraphs: boolean): boolean {
  const q = query.trim().toLocaleLowerCase()
  if (!q) return true
  return [
    displayTextForSide(row.left, preserveParagraphs),
    displayTextForSide(row.right, preserveParagraphs),
    row.left?.text ?? '',
    row.right?.text ?? '',
  ].some((text) => text.toLocaleLowerCase().includes(q))
}

export function collectFindMatches(
  rows: Row[],
  query: string,
  preserveParagraphs: boolean,
): FindMatch[] {
  const q = query.trim().toLocaleLowerCase()
  if (!q) return []
  const matches: FindMatch[] = []
  for (const row of rows) {
    for (const sideName of ['left', 'right'] as const) {
      const text = displayTextForSide(row[sideName], preserveParagraphs).toLocaleLowerCase()
      if (!text) continue
      let pos = 0
      let localIndex = 0
      while ((pos = text.indexOf(q, pos)) !== -1) {
        matches.push({ rowId: row.id, side: sideName, localIndex })
        localIndex++
        pos += q.length
      }
    }
  }
  return matches
}

export function buildDisplayItems(options: {
  allRows: Row[]
  onlyChanges: boolean
  differenceType: string
  reviewFilter: 'ALL' | 'PENDING' | 'CONFIRMED' | 'FLAGGED'
  reviewStates: Record<number, { status: 'pending' | 'confirmed' | 'flagged' }>
  search: string
  filterBySearch: boolean
  contextRadius: number
  expandedRowIds: Set<number>
  preserveParagraphs: boolean
}): { items: DisplayItem[]; visibleRows: Row[]; changes: Row[] } {
  const {
    allRows,
    onlyChanges,
    differenceType,
    reviewFilter,
    reviewStates,
    search,
    filterBySearch,
    contextRadius,
    expandedRowIds,
    preserveParagraphs,
  } = options
  const q = search.trim()

  const matchesDiffAndReview = (row: Row) => {
    if (row.type === 'EQUAL') return differenceType === 'ALL' && reviewFilter === 'ALL'
    if (differenceType !== 'ALL' && row.type !== differenceType) return false
    if (reviewFilter !== 'ALL') {
      const status = reviewStates[row.id]?.status ?? 'pending'
      if (reviewFilter === 'PENDING' && status !== 'pending') return false
      if (reviewFilter === 'CONFIRMED' && status !== 'confirmed') return false
      if (reviewFilter === 'FLAGGED' && status !== 'flagged') return false
    }
    return true
  }

  const contextIndices = new Set<number>()
  if (onlyChanges && contextRadius > 0) {
    allRows.forEach((row, index) => {
      if (row.type !== 'EQUAL' && matchesDiffAndReview(row)) {
        for (
          let n = Math.max(0, index - contextRadius);
          n <= Math.min(allRows.length - 1, index + contextRadius);
          n++
        ) {
          contextIndices.add(n)
        }
      }
    })
  }

  const items: DisplayItem[] = []
  const visibleRows: Row[] = []
  const changes: Row[] = []
  let pendingFold: Row[] = []
  let lastChangeId: number | null = null

  const flushFold = (nextChangeId: number | null) => {
    if (!pendingFold.length) return
    const charCount = pendingFold.reduce(
      (sum, r) => sum + (r.left?.text.length || r.right?.text.length || 0),
      0,
    )
    items.push({
      kind: 'fold',
      key: `fold-${pendingFold[0]!.id}-${pendingFold[pendingFold.length - 1]!.id}`,
      hiddenRowIds: pendingFold.map((r) => r.id),
      hiddenCount: pendingFold.length,
      charCount,
      beforeChangeId: lastChangeId,
      afterChangeId: nextChangeId,
    })
    pendingFold = []
  }

  for (let i = 0; i < allRows.length; i++) {
    const row = allRows[i]!
    const isChange = row.type !== 'EQUAL'

    if (filterBySearch && q && !rowMatchesQuery(row, q, preserveParagraphs)) {
      continue
    }

    if (isChange) {
      if (!matchesDiffAndReview(row)) continue
      flushFold(row.id)
      const changeIndex = changes.length
      changes.push(row)
      visibleRows.push(row)
      items.push({ kind: 'row', key: `row-${row.id}`, row, changeIndex })
      lastChangeId = row.id
      continue
    }

    // EQUAL row
    if (differenceType !== 'ALL' || reviewFilter !== 'ALL') {
      continue
    }

    const searchAutoReveal = !!q && !filterBySearch && rowMatchesQuery(row, q, preserveParagraphs)
    const shouldShow =
      !onlyChanges ||
      contextIndices.has(i) ||
      expandedRowIds.has(row.id) ||
      searchAutoReveal

    if (shouldShow) {
      flushFold(null)
      visibleRows.push(row)
      items.push({ kind: 'row', key: `row-${row.id}`, row, changeIndex: -1 })
    } else if (!filterBySearch) {
      pendingFold.push(row)
    }
  }
  flushFold(null)

  return { items, visibleRows, changes }
}

/**
 * Lightweight client-side moved-paragraph hint: pairs high-similarity DELETE and INSERT
 * rows without modifying diff statistics.
 */
export function detectMovedHints(rows: Row[]): Map<number, MovedHint> {
  const hints = new Map<number, MovedHint>()
  const deletes = rows.filter(
    (r) => r.type === 'DELETE' && (r.left?.text.replace(/\s+/g, '').length ?? 0) >= 14,
  )
  const inserts = rows.filter(
    (r) => r.type === 'INSERT' && (r.right?.text.replace(/\s+/g, '').length ?? 0) >= 14,
  )
  if (!deletes.length || !inserts.length || deletes.length * inserts.length > 25000) return hints

  const bigrams = (text: string) => {
    const clean = text.replace(/\s+/g, '')
    const set = new Set<string>()
    for (let i = 0; i < clean.length - 1; i++) set.add(clean.slice(i, i + 2))
    return set
  }

  const delSets = deletes.map((r) => ({ row: r, set: bigrams(r.left!.text) }))
  const insSets = inserts.map((r) => ({ row: r, set: bigrams(r.right!.text) }))
  const usedIns = new Set<number>()

  for (const d of delSets) {
    let bestRow: Row | null = null
    let bestScore = 0
    for (const ins of insSets) {
      if (usedIns.has(ins.row.id)) continue
      let inter = 0
      for (const gram of d.set) if (ins.set.has(gram)) inter++
      const union = d.set.size + ins.set.size - inter
      const score = union > 0 ? inter / union : 0
      if (score > bestScore) {
        bestScore = score
        bestRow = ins.row
      }
    }
    if (bestRow && bestScore >= 0.78) {
      usedIns.add(bestRow.id)
      hints.set(d.row.id, { pairRowId: bestRow.id, similarity: bestScore })
      hints.set(bestRow.id, { pairRowId: d.row.id, similarity: bestScore })
    }
  }
  return hints
}

export function lowConfidenceRegions(rows: Row[], threshold: number) {
  return rows.flatMap((row) =>
    (['left', 'right'] as const).flatMap((side) => {
      const source = row[side]
      if (!source) return []
      const regions = source.sourceRanges?.length
        ? source.sourceRanges.map((range) => ({
            ...source,
            source: range.source,
            originalText: Array.from(source.originalText ?? source.text)
              .slice(range.start, range.end)
              .join(''),
          }))
        : [source]
      return regions
        .filter(
          (region) => region.source?.confidence != null && region.source.confidence < threshold,
        )
        .map((region) => ({ side, source: region, rowId: row.id }))
    }),
  )
}

export function defaultCompareOptions(): CompareOptionPayload {
  return {
    ignoreHeadersFooters: false,
    ignoreFootnotes: false,
    ignoreFullHalfWidth: false,
    ignorePunctuation: false,
    ignoreCase: false,
    ignorePatterns: '',
  }
}

export function parseCompareOptions(config?: Record<string, string> | null): CompareOptionPayload {
  const c = config || {}
  return {
    ignoreHeadersFooters: c.ignoreHeadersFooters === 'true',
    ignoreFootnotes: c.ignoreFootnotes === 'true',
    ignoreFullHalfWidth: c.ignoreFullHalfWidth === 'true',
    ignorePunctuation: c.ignorePunctuation === 'true',
    ignoreCase: c.ignoreCase === 'true',
    ignorePatterns: c.ignorePatterns || '',
  }
}

export function countCustomIgnoreRules(patterns: string): number {
  return patterns
    .split(/\r?\n/)
    .map((line) => line.trim())
    .filter(Boolean).length
}

export function activeCompareOptionLabels(opts: CompareOptionPayload): string[] {
  const labels: string[] = []
  if (opts.ignoreHeadersFooters) labels.push('忽略页眉页脚')
  if (opts.ignoreFootnotes) labels.push('忽略脚注/尾注')
  if (opts.ignoreFullHalfWidth) labels.push('忽略全角/半角')
  if (opts.ignorePunctuation) labels.push('忽略标点符号')
  if (opts.ignoreCase) labels.push('忽略英文大小写')
  const ruleCount = countCustomIgnoreRules(opts.ignorePatterns)
  if (ruleCount > 0) labels.push(`自定义规则(${ruleCount})`)
  return labels
}

function summarizeChangedSpans(side: Side | null, kind: 'DELETE' | 'INSERT'): string {
  if (!side) return ''
  const changed = side.spans
    .filter((s) => s.kind === kind)
    .map((s) => s.text)
    .join(' / ')
    .replace(/\s+/g, ' ')
    .trim()
  const text = changed || side.text.replace(/\s+/g, ' ').trim()
  return text.length > 120 ? `${text.slice(0, 120)}…` : text
}

/**
 * Formats a clean, paste-ready Markdown summary of comparison differences and review annotations.
 */
export function formatDiffSummary(
  task: Pick<Task, 'name' | 'mode' | 'leftFilename' | 'rightFilename' | 'configuration'>,
  result: Pick<Result, 'summary' | 'rows'>,
  reviewMap: TaskReviewMap,
  onlyFlagged = false,
): string {
  const opts = activeCompareOptionLabels(parseCompareOptions(task.configuration))
  const diffs = result.rows.filter((r) => r.type !== 'EQUAL')
  const filtered = onlyFlagged
    ? diffs.filter((r) => reviewMap[r.id]?.status === 'flagged')
    : diffs
  const lines: string[] = [
    `# 合同比对${onlyFlagged ? '待复核清单' : '差异清单'}：${task.name}`,
    `- 基准文件（A）：${task.leftFilename}`,
    `- 待审文件（B）：${task.rightFilename}`,
    `- 差异统计：共 ${result.summary.total} 处（新增 ${result.summary.inserted} / 删除 ${result.summary.deleted} / 修改 ${result.summary.replaced}）`,
  ]
  if (opts.length) lines.push(`- 忽略选项：${opts.join('、')}`)
  if (!filtered.length) {
    lines.push('', onlyFlagged ? '当前没有标记为“待复核”的差异项。' : '未发现文本差异。')
    return lines.join('\n')
  }
  lines.push('')
  filtered.forEach((row, idx) => {
    const loc =
      row.left?.source?.location ||
      row.right?.source?.location ||
      (row.left?.line ? `第 ${row.left.line} 行` : `第 ${row.right?.line ?? '?'} 行`)
    const rev = reviewMap[row.id]
    const statusTag =
      rev?.status === 'confirmed'
        ? ' [已确认]'
        : rev?.status === 'flagged'
          ? ' [待复核]'
          : ''
    lines.push(`${idx + 1}. **${typeLabels[row.type]}**（${loc}）${statusTag}`)
    if (row.left && row.type !== 'INSERT') {
      lines.push(`   - 基准删除：${summarizeChangedSpans(row.left, 'DELETE')}`)
    }
    if (row.right && row.type !== 'DELETE') {
      lines.push(`   - 待审新增：${summarizeChangedSpans(row.right, 'INSERT')}`)
    }
    if (rev?.note?.trim()) {
      lines.push(`   - 核对备注：${rev.note.trim()}`)
    }
  })
  return lines.join('\n')
}
