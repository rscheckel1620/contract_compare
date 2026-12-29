import { describe, expect, it } from 'vitest'
import {
  activeCompareOptionLabels,
  buildDisplayItems,
  collectFindMatches,
  detectMovedHints,
  filterRows,
  formatDiffSummary,
  lowConfidenceRegions,
  mapSpansToDisplay,
  parseCompareOptions,
} from '../src/diff'
import { summarizeReviews } from '../src/reviewStore'
import type { Row, Side } from '../src/types'

const rows: Row[] = [
  {
    id: 0,
    type: 'EQUAL',
    left: { line: 1, text: '合同 Agreement', spans: [] },
    right: { line: 1, text: '合同 Agreement', spans: [] },
  },
  { id: 1, type: 'DELETE', left: { line: 2, text: '不承担责任', spans: [] }, right: null },
  { id: 2, type: 'INSERT', left: null, right: { line: 2, text: '付款 60 日', spans: [] } },
]
describe('result filtering', () => {
  it('retains source context around adjacent changes without duplicates', () => {
    expect(filterRows(rows, true, '', 1).map((row) => row.id)).toEqual([0, 1, 2])
    expect(filterRows(rows, true, 'Agreement', 1).map((row) => row.id)).toEqual([0])
  })
  it('searches added and deleted text without dereferencing missing counterparts', () => {
    expect(filterRows(rows, true, '责任').map((r) => r.id)).toEqual([1])
    expect(filterRows(rows, true, '60').map((r) => r.id)).toEqual([2])
  })
  it('keeps stable source identifiers and never changes the input result', () => {
    expect(filterRows(rows, true, '').map((r) => r.id)).toEqual([1, 2])
    expect(rows.length).toBe(3)
    expect(filterRows(rows, false, 'agreement').map((r) => r.id)).toEqual([0])
  })
  it('includes unchanged OCR text in review independently of difference filtering', () => {
    const source = { page: 1, location: '第 1 页', method: 'OCR', confidence: 0.89, polygon: null }
    const unchanged: Row = {
      ...rows[0]!,
      left: { ...rows[0]!.left!, source },
      right: { ...rows[0]!.right!, source: { ...source, confidence: 0.95 } },
    }
    expect(filterRows([unchanged], true, '')).toEqual([])
    expect(
      lowConfidenceRegions([unchanged], 0.9).map(({ side, rowId }) => ({ side, rowId })),
    ).toEqual([{ side: 'left', rowId: 0 }])
    expect(lowConfidenceRegions([unchanged], 0.85)).toEqual([])
  })
  it('retains low confidence provenance inside a cross-page content region', () => {
    const source = { page: 1, location: '第 1 页', method: 'TEXT', confidence: null, polygon: null }
    const crossPage: Row = {
      id: 8,
      type: 'EQUAL',
      left: {
        line: 1,
        text: '😀甲乙',
        originalText: '😀甲\n乙',
        spans: [],
        source,
        sourceRanges: [
          { start: 0, end: 3, source },
          { start: 3, end: 4, source: { ...source, page: 2, method: 'OCR', confidence: 0.7 } },
        ],
      },
      right: null,
    }
    const review = lowConfidenceRegions([crossPage], 0.9)
    expect(review).toHaveLength(1)
    expect(review[0]!.source.originalText).toBe('乙')
    expect(review[0]!.source.source!.page).toBe(2)
  })
})

describe('Beyond Compare workbench utilities', () => {
  it('maps normalized diff spans back to originalText preserving paragraph breaks and Unicode', () => {
    const side: Side = {
      line: 1,
      text: '甲方不得转让😀',
      originalText: '甲方\n不得\n转让😀',
      // codepoints: 0:甲 1:方 2:\n 3:不 4:得 5:\n 6:转 7:让 8:😀 (len 9)
      originalOffsets: [0, 1, 3, 4, 6, 7, 8, 9],
      spans: [
        { kind: 'EQUAL', start: 0, end: 2, text: '甲方' },
        { kind: 'DELETE', start: 2, end: 3, text: '不' },
        { kind: 'EQUAL', start: 3, end: 7, text: '得转让😀' },
      ],
    }
    const mapped = mapSpansToDisplay(side, true)
    expect(mapped).toEqual([
      { kind: 'EQUAL', text: '甲方\n' },
      { kind: 'DELETE', text: '不' },
      { kind: 'EQUAL', text: '得\n转让😀' },
    ])
    expect(mapped.map((s) => s.text).join('')).toBe(side.originalText)
    expect(mapSpansToDisplay(side, false).map((s) => s.text).join('')).toBe(side.text)
  })

  it('builds foldable unchanged sections and auto-reveals matches during in-page find', () => {
    const sample: Row[] = [
      { id: 0, type: 'EQUAL', left: { line: 1, text: '第一条 总则', spans: [] }, right: { line: 1, text: '第一条 总则', spans: [] } },
      { id: 1, type: 'EQUAL', left: { line: 2, text: '第二条 保密条款', spans: [] }, right: { line: 2, text: '第二条 保密条款', spans: [] } },
      { id: 2, type: 'REPLACE', left: { line: 3, text: '金额30元', spans: [] }, right: { line: 3, text: '金额60元', spans: [] } },
      { id: 3, type: 'EQUAL', left: { line: 4, text: '附则结束', spans: [] }, right: { line: 4, text: '附则结束', spans: [] } },
    ]
    const folded = buildDisplayItems({
      allRows: sample,
      onlyChanges: true,
      differenceType: 'ALL',
      reviewFilter: 'ALL',
      reviewStates: {},
      search: '',
      filterBySearch: false,
      contextRadius: 0,
      expandedRowIds: new Set(),
      preserveParagraphs: true,
    })
    expect(folded.items.map((it) => it.kind)).toEqual(['fold', 'row', 'fold'])
    expect(folded.items[0]!.kind === 'fold' && folded.items[0]!.hiddenRowIds).toEqual([0, 1])

    // Searching "保密" auto-reveals row 1 while keeping row 2 intact
    const found = buildDisplayItems({
      allRows: sample,
      onlyChanges: true,
      differenceType: 'ALL',
      reviewFilter: 'ALL',
      reviewStates: {},
      search: '保密',
      filterBySearch: false,
      contextRadius: 0,
      expandedRowIds: new Set(),
      preserveParagraphs: true,
    })
    expect(found.visibleRows.map((r) => r.id)).toEqual([1, 2])
    expect(collectFindMatches(found.visibleRows, '保密', true)).toHaveLength(2)
  })

  it('detects moved paragraphs and summarizes review progress', () => {
    const movedText = '双方应当对在履行本合同过程中获知的商业秘密承担严格保密义务。'
    const sample: Row[] = [
      { id: 10, type: 'DELETE', left: { line: 1, text: movedText, spans: [] }, right: null },
      { id: 20, type: 'INSERT', left: null, right: { line: 9, text: movedText, spans: [] } },
    ]
    const hints = detectMovedHints(sample)
    expect(hints.get(10)?.pairRowId).toBe(20)
    expect(hints.get(20)?.pairRowId).toBe(10)

    const summary = summarizeReviews([10, 20], {
      10: { status: 'confirmed', note: '', updatedAt: '' },
      20: { status: 'flagged', note: '需法务复核', updatedAt: '' },
    })
    expect(summary).toEqual({ total: 2, confirmed: 1, flagged: 1, pending: 0 })
  })

  it('parses compare options and formats Markdown diff summary including flagged filter', () => {
    const opts = parseCompareOptions({
      ignoreHeadersFooters: 'true',
      ignoreFullHalfWidth: 'true',
      ignorePatterns: '内部机密\n/DRAFT/',
    })
    expect(opts.ignoreHeadersFooters).toBe(true)
    expect(opts.ignoreFootnotes).toBe(false)
    expect(activeCompareOptionLabels(opts)).toEqual([
      '忽略页眉页脚',
      '忽略全角/半角',
      '自定义规则(2)',
    ])

    const mdAll = formatDiffSummary(
      {
        name: '服务协议对比',
        mode: 'CONTENT',
        leftFilename: 'a.docx',
        rightFilename: 'b.docx',
        configuration: { ignoreHeadersFooters: 'true' },
      },
      { summary: { inserted: 1, deleted: 1, replaced: 0, total: 2 }, rows },
      { 1: { status: 'flagged', note: '责任条款被删除', updatedAt: '' } },
      false,
    )
    expect(mdAll).toContain('忽略页眉页脚')
    expect(mdAll).toContain('不承担责任')
    expect(mdAll).toContain('付款 60 日')
    expect(mdAll).toContain('责任条款被删除')

    const mdFlagged = formatDiffSummary(
      {
        name: '服务协议对比',
        mode: 'CONTENT',
        leftFilename: 'a.docx',
        rightFilename: 'b.docx',
        configuration: {},
      },
      { summary: { inserted: 1, deleted: 1, replaced: 0, total: 2 }, rows },
      { 1: { status: 'flagged', note: '责任条款被删除', updatedAt: '' } },
      true,
    )
    expect(mdFlagged).toContain('不承担责任')
    expect(mdFlagged).not.toContain('付款 60 日')
  })
})
