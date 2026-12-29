import { describe, expect, it } from 'vitest'
import { canonicalText, fontAscentRatio, locateText, pageMarks } from '../src/preview'
import type { Side } from '../src/types'

function side(before: string, changed: string, after: string): Side {
  return {
    line: 1,
    text: before + changed + after,
    spans: [
      { kind: 'EQUAL', text: before, start: 0, end: before.length },
      { kind: 'DELETE', text: changed, start: before.length, end: before.length + changed.length },
      { kind: 'EQUAL', text: after, start: 0, end: 0 },
    ],
  }
}
describe('original page location', () => {
  it('normalizes CJK font metrics to the rendered em box instead of lifting highlights', () => {
    expect(fontAscentRatio(1.069, -0.293)).toBeCloseTo(0.784875)
    expect(fontAscentRatio(1.16, -0.288)).toBeCloseTo(0.801105)
    expect(fontAscentRatio(0.859375, -0.140625)).toBe(0.859375)
    expect(fontAscentRatio(undefined, undefined)).toBe(0.85)
    expect(fontAscentRatio(1.16, undefined)).toBe(0.85)
  })
  it('locates the changed digit through PDF spacing and retains raw offsets', () => {
    const source = '条款金额 10000 元。日期 30 日。😀'
    const normalized = canonicalText(source)
    const target = side('条款金额1', '0', '000元。日期30日。')
    const result = locateText(normalized.text, target)
    expect(result.status).toBe('exact')
    expect(result.ranges.map((r) => normalized.text.slice(r.start, r.end))).toEqual(['0'])
    expect(source.slice(normalized.offsets[normalized.text.indexOf('😀')])).toBe('😀')
  })
  it('does not jump to an arbitrary repeated clause', () => {
    const target = side('甲方', '不得', '转让。')
    const text = canonicalText('甲方不得转让。乙方义务。甲方不得转让。').text
    const result = locateText(text, target)
    expect(result.status).toBe('ambiguous')
    expect(result.ranges).toEqual([])
    expect(result.candidates).toHaveLength(2)
    expect(locateText(text, target, [{ start: 12, end: text.length }]).status).toBe('exact')
  })
  it('uses unique context when a page counter interrupts a longer change', () => {
    const change =
      '这是被删除的条款内容甲方应当履行通知义务不得擅自变更合同约定并且应当提供完整的书面材料供乙方审核双方确认后正式执行'
    const target = side('前文。', change, '。后文')
    const text = '前文。' + change.slice(0, 32) + '4' + change.slice(32) + '。后文'
    const result = locateText(text, target)
    expect(result.ranges.length).toBeGreaterThan(0)
    expect(result.ranges.map((r) => text.slice(r.start, r.end)).join('')).toBe(change)
  })
  it('refuses a bare numeric guess after losing context', () => {
    const result = locateText('别的条款共有5项内容', side('错误的原文', '5', '无法对齐'))
    expect(result.status).toBe('missing')
    expect(result.ranges).toEqual([])
  })
  it('locates the exact deletion gap even when interrupted by a page footer without highlighting unrelated text', () => {
    const before = '合同条款前面的上下文文字需要保留并且由双方各执一份。'
    const after = '根据双方共同约定应当履行合同责任并遵守保密义务。'
    const target = side(before, '', after)
    const result = locateText(before + '9' + after, target, [], [Array.from(before).length])
    expect(result.status).toBe('exact')
    expect(result.context).toBe(true)
    expect(result.ranges).toHaveLength(1)
    // Zero-width gap marker right after `before`, not highlighting surrounding text
    expect(result.ranges[0]).toEqual({ start: before.length, end: before.length })
  })
  it('marks only the exact gap point on the unchanged counterpart instead of highlighting surrounding words', () => {
    const target = side('文档标题与前面的介绍文字。', '', '甲方：乙方：签订日期：后续正文。')
    const anchor = Array.from('文档标题与前面的介绍文字。甲方：').length
    const result = locateText(target.text, target, [], [anchor])
    expect(result.context).toBe(true)
    expect(result.status).toBe('exact')
    expect(result.ranges).toEqual([{ start: anchor, end: anchor }])
    const marks = pageMarks(
      [
        { start: 0, end: 13, page: 1, box: [0.1, 0.1, 0.5, 0.03] },
        { start: 13, end: 16, page: 1, box: [0.1, 0.2, 0.15, 0.03] },
        { start: 16, end: 29, page: 1, box: [0.1, 0.3, 0.5, 0.03] },
      ],
      result.ranges,
    )
    expect(marks).toHaveLength(1)
    expect(marks[0]!.kind).toBe('caret')
    // Caret sits at the right edge of "甲方：" (x=0.1 + width=0.15 = 0.25), width=0.004
    expect(marks[0]!.box[0] + marks[0]!.box[2] / 2).toBeCloseTo(0.25)
    expect(marks[0]!.box[2]).toBeLessThan(0.01)
  })
  it('places caret precisely between characters when a word is deleted mid-phrase (e.g. 变更[劳动]合同 -> 变更合同)', () => {
    const target = side('年月日附件2变更', '', '合同一、经甲乙双')
    const anchor = Array.from('年月日附件2变更').length
    const result = locateText(target.text, target, [], [anchor])
    expect(result.status).toBe('exact')
    expect(result.ranges).toEqual([{ start: anchor, end: anchor }])
    const marks = pageMarks(
      [
        { start: 0, end: 3, page: 1, box: [0.5, 0.2, 0.12, 0.03] },
        { start: 3, end: 6, page: 1, box: [0.2, 0.3, 0.1, 0.03] },
        { start: 6, end: 10, page: 1, box: [0.4, 0.4, 0.16, 0.03] },
        { start: 10, end: 16, page: 1, box: [0.1, 0.5, 0.24, 0.03] },
      ],
      result.ranges,
    )
    // Only ONE caret mark inside "变更合同" (x=0.4..0.56, midpoint=0.48), zero marks on 年月日 / 附件2 / 一、经甲乙双
    expect(marks).toHaveLength(1)
    expect(marks[0]!.kind).toBe('caret')
    expect(marks[0]!.box[0] + marks[0]!.box[2] / 2).toBeCloseTo(0.48)
  })
  it('disambiguates repeated closing clauses using neighboring rows without guessing', () => {
    const repeated = '日签订的劳动合同中的约定继续履行。甲方（盖章）乙方（签字）'
    const doc =
      '附件1续订劳动合同二、除以上约定事项外，其他事项仍按照双方于年月' +
      repeated +
      '附件2变更劳动合同二、除以上约定事项外，其他事项仍按照双方于年月' +
      repeated
    const target = side('日签订的劳动合同中的约定', '继续履行', '。甲方（盖章）乙方（签字）')
    // Without neighbors, it remains honestly ambiguous
    expect(locateText(doc, target).status).toBe('ambiguous')
    // With preceding row neighbor context from Attachment 2, it resolves uniquely to the second occurrence
    const located = locateText(doc, target, [], [], {
      prefix: '附件2变更劳动合同二、除以上约定事项外，其他事项仍按照双方于年月',
      suffix: '',
    })
    expect(located.status).toBe('exact')
    expect(located.ranges).toHaveLength(1)
    expect(doc.slice(located.ranges[0]!.start, located.ranges[0]!.end)).toBe('继续履行')
    expect(located.ranges[0]!.start).toBeGreaterThan(doc.indexOf('附件2'))
  })
  it('locates a changed digit at a page start using the following context', () => {
    const target = side(
      '每日工作不得超过3小时，每月不得超过3',
      '0',
      '小时。甲方不得强迫乙方加班加点。',
    )
    const text = '每日工作不得超过3小时，1每月不得超过30小时。甲方不得强迫乙方加班加点。'
    const result = locateText(text, target)
    expect(result.status).toBe('exact')
    expect(result.ranges.map((range) => text.slice(range.start, range.end))).toEqual(['0'])
  })
  it('maps a cross-page edit to both pages and preserves Unicode', () => {
    const marks = pageMarks(
      [
        { start: 0, end: 4, page: 1, box: [0.1, 0.8, 0.4, 0.03] },
        { start: 4, end: 8, page: 2, box: [0.1, 0.1, 0.4, 0.03] },
      ],
      [{ start: 2, end: 6 }],
    )
    expect(marks.map((m) => m.page)).toEqual([1, 2])
    expect(marks[0]!.box[2]).toBeCloseTo(0.2)
    expect(canonicalText('Ａ a 0 😀\n不').text).toBe('Ａa0😀不')
  })
})
