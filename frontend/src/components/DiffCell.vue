<script setup lang="ts">
import { computed } from 'vue'
import type { Row, Side } from '../types'
import { mapSpansToDisplay, typeLabels, type MovedHint } from '../diff'

const props = withDefaults(
  defineProps<{
    side: Side | null
    type: Row['type']
    query: string
    threshold: number
    preserveParagraphs?: boolean
    showWhitespace?: boolean
    activeMatchLocalIndex?: number
    movedHint?: MovedHint | null
  }>(),
  {
    preserveParagraphs: true,
    showWhitespace: false,
    activeMatchLocalIndex: -1,
    movedHint: null,
  },
)
const emit = defineEmits<{
  preview: [source: Side]
  jumpMoved: [pairRowId: number]
}>()

interface RenderPiece {
  text: string
  ws: string
}

function splitWhitespace(text: string, show: boolean): RenderPiece[] {
  if (!show) return [{ text, ws: '' }]
  const out: RenderPiece[] = []
  let buf = ''
  const flush = () => {
    if (buf) {
      out.push({ text: buf, ws: '' })
      buf = ''
    }
  }
  for (const ch of text) {
    if (ch === ' ') {
      flush()
      out.push({ text: ' ', ws: 'ws-space' })
    } else if (ch === '\u3000') {
      flush()
      out.push({ text: '\u3000', ws: 'ws-full' })
    } else if (ch === '\t') {
      flush()
      out.push({ text: '\t', ws: 'ws-tab' })
    } else if (ch === '\n') {
      flush()
      out.push({ text: '\n', ws: 'ws-nl' })
    } else {
      buf += ch
    }
  }
  flush()
  return out
}

const tokens = computed(() => {
  if (!props.side) return []
  const displaySpans = mapSpansToDisplay(props.side, props.preserveParagraphs)
  const fullText = displaySpans.map((s) => s.text).join('')
  const query = props.query.trim().toLocaleLowerCase()
  const lower = fullText.toLocaleLowerCase()
  const matches: [number, number, number][] = []
  if (query) {
    let position = 0
    let matchIdx = 0
    while ((position = lower.indexOf(query, position)) !== -1) {
      matches.push([position, position + query.length, matchIdx++])
      position += query.length
    }
  }
  let offset = 0
  return displaySpans.flatMap((span) => {
    const start = offset
    offset += span.text.length
    const cuts = new Set([0, span.text.length])
    for (const [from, to] of matches) {
      if (from < offset && to > start) {
        cuts.add(Math.max(0, from - start))
        cuts.add(Math.min(span.text.length, to - start))
      }
    }
    const points = [...cuts].sort((a, b) => a - b)
    return points.slice(0, -1).map((point, index) => {
      const pieceText = span.text.slice(point, points[index + 1])
      const absPos = start + point
      const hit = matches.find(([from, to]) => absPos >= from && absPos < to)
      return {
        text: pieceText,
        pieces: splitWhitespace(pieceText, props.showWhitespace),
        kind: span.kind,
        found: !!hit,
        activeHit: !!hit && hit[2] === props.activeMatchLocalIndex,
      }
    })
  })
})

function onSpanClick(side: Side, kind: string) {
  if (kind === 'EQUAL') return
  // Never hijack drag-selection when the user is selecting text to copy.
  const selectedText = window.getSelection?.()?.toString() || ''
  if (selectedText.length > 0) return
  emit('preview', side)
}
</script>

<template>
  <div class="diff-cell" :class="{ placeholder: !side }">
    <template v-if="side">
      <button
        type="button"
        class="line-number source-button"
        :title="`${side.source?.location || '查看原文'}（点击定位原文）`"
        @click.stop="$emit('preview', side)"
      >
        {{
          side.blockId?.startsWith('flow-')
            ? side.source?.page
              ? `P${side.source.page}`
              : '原文'
            : side.line
        }}
      </button>
      <div class="line-content">
        <span
          v-for="(token, index) in tokens"
          :key="index"
          :class="`span-${token.kind.toLowerCase()}`"
          :role="token.kind !== 'EQUAL' ? 'button' : undefined"
          :tabindex="token.kind !== 'EQUAL' ? 0 : undefined"
          :title="token.kind !== 'EQUAL' ? '点击在两份原文中定位这处差异（拖选可复制文字）' : undefined"
          @click="onSpanClick(side, token.kind)"
          @keydown.enter="token.kind !== 'EQUAL' && $emit('preview', side)"
          @keydown.space.prevent="token.kind !== 'EQUAL' && $emit('preview', side)"
          ><mark v-if="token.found" class="search-hit" :class="{ 'active-hit': token.activeHit }"
            ><template v-for="(p, pi) in token.pieces" :key="pi"
              ><span v-if="p.ws" class="ws-char" :class="p.ws">{{ p.text }}</span
              ><template v-else>{{ p.text }}</template></template
            ></mark
          ><template v-else
            ><template v-for="(p, pi) in token.pieces" :key="pi"
              ><span v-if="p.ws" class="ws-char" :class="p.ws">{{ p.text }}</span
              ><template v-else>{{ p.text }}</template></template
            ></template
          ></span
        >
        <span v-if="side.text === ''" class="empty-line">↵</span>
        <div v-if="movedHint" class="moved-hint-inline">
          <button type="button" @click.stop="$emit('jumpMoved', movedHint.pairRowId)">
            疑似段落移动（{{ Math.round(movedHint.similarity * 100) }}%）· 定位对应处
          </button>
        </div>
        <small
          v-if="side.source?.confidence != null && side.source.confidence < threshold"
          class="low-confidence"
          >OCR 低分，请核对</small
        >
      </div>
      <span v-if="type !== 'EQUAL'" class="change-label">{{ typeLabels[type] }}</span>
    </template>
    <span v-else class="placeholder-label">此处无对应内容</span>
  </div>
</template>
