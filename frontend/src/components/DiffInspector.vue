<script setup lang="ts">
import { computed, ref } from 'vue'
import { Check, Flag, CopyDocument, ArrowDown, ArrowUp, View } from '@element-plus/icons-vue'
import { ElMessage } from 'element-plus'
import type { Row } from '../types'
import { mapSpansToDisplay, displayTextForSide, typeLabels, type MovedHint } from '../diff'
import type { ReviewStatus, RowReview } from '../reviewStore'

const props = defineProps<{
  row: Row | null
  changeNumber: number
  totalChanges: number
  preserveParagraphs: boolean
  showWhitespace: boolean
  review: RowReview | undefined
  movedHint: MovedHint | null
  open: boolean
}>()

const emit = defineEmits<{
  'update:open': [value: boolean]
  setStatus: [rowId: number, status: ReviewStatus]
  setNote: [rowId: number, note: string]
  openOriginal: [rowId: number]
  jumpRow: [rowId: number]
}>()

const height = ref(142)

const leftSpans = computed(() =>
  props.row?.left ? mapSpansToDisplay(props.row.left, props.preserveParagraphs) : [],
)
const rightSpans = computed(() =>
  props.row?.right ? mapSpansToDisplay(props.row.right, props.preserveParagraphs) : [],
)

function renderPieces(text: string) {
  if (!props.showWhitespace) return [{ text, ws: '' }]
  const out: { text: string; ws: string }[] = []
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

async function copySide(side: 'left' | 'right') {
  if (!props.row) return
  const text = displayTextForSide(props.row[side], props.preserveParagraphs)
  if (!text) return
  try {
    await navigator.clipboard.writeText(text)
    ElMessage.success(side === 'left' ? '已复制基准文字' : '已复制待审文字')
  } catch {
    ElMessage.warning('浏览器限制自动复制，请手动选中复制')
  }
}

let startY = 0
let startH = 142
function startResize(event: PointerEvent) {
  const handle = event.currentTarget as HTMLElement
  handle.setPointerCapture(event.pointerId)
  startY = event.clientY
  startH = height.value
}
function onResize(event: PointerEvent) {
  const handle = event.currentTarget as HTMLElement
  if (!handle.hasPointerCapture(event.pointerId)) return
  height.value = Math.max(96, Math.min(340, startH + (startY - event.clientY)))
}
function stopResize(event: PointerEvent) {
  const handle = event.currentTarget as HTMLElement
  if (handle.hasPointerCapture(event.pointerId)) handle.releasePointerCapture(event.pointerId)
}

const currentStatus = computed<ReviewStatus>(() => props.review?.status ?? 'pending')
</script>

<template>
  <section class="diff-inspector" :class="{ collapsed: !open }" aria-label="上下对齐细节对比栏">
    <div
      v-if="open"
      class="inspector-resizer"
      role="separator"
      aria-orientation="horizontal"
      aria-label="调整细节对比栏高度"
      @pointerdown="startResize"
      @pointermove="onResize"
      @pointerup="stopResize"
      @pointercancel="stopResize"
    />
    <header class="inspector-bar">
      <button
        type="button"
        class="inspector-toggle"
        :aria-expanded="open"
        @click="emit('update:open', !open)"
      >
        <el-icon><component :is="open ? ArrowDown : ArrowUp" /></el-icon>
        <strong>细节对齐对比</strong>
      </button>
      <template v-if="row">
        <span class="inspector-badge" :class="row.type.toLowerCase()">
          {{ changeNumber > 0 ? `#${changeNumber} / ${totalChanges} · ` : ''
          }}{{ typeLabels[row.type] }}
        </span>
        <span class="inspector-loc">
          {{ row.left?.source?.location || (row.left ? `基准行 ${row.left.line}` : '基准无') }}
          ↔
          {{ row.right?.source?.location || (row.right ? `待审行 ${row.right.line}` : '待审无') }}
        </span>
        <button
          v-if="movedHint"
          type="button"
          class="inspector-moved-pill"
          @click="emit('jumpRow', movedHint.pairRowId)"
        >
          疑似段落移动（相似度 {{ Math.round(movedHint.similarity * 100) }}%）· 跳转对应处
        </button>
        <div class="inspector-actions">
          <template v-if="row.type !== 'EQUAL'">
            <el-button
              size="small"
              :type="currentStatus === 'confirmed' ? 'success' : 'default'"
              :plain="currentStatus !== 'confirmed'"
              :icon="Check"
              @click="
                emit(
                  'setStatus',
                  row.id,
                  currentStatus === 'confirmed' ? 'pending' : 'confirmed',
                )
              "
              >{{ currentStatus === 'confirmed' ? '已确认' : '确认 (Space)' }}</el-button
            >
            <el-button
              size="small"
              :type="currentStatus === 'flagged' ? 'warning' : 'default'"
              :plain="currentStatus !== 'flagged'"
              :icon="Flag"
              @click="
                emit('setStatus', row.id, currentStatus === 'flagged' ? 'pending' : 'flagged')
              "
              >存疑</el-button
            >
            <input
              class="inspector-note-input"
              type="text"
              :value="review?.note || ''"
              placeholder="添加审阅备注…"
              aria-label="当前差异审阅备注"
              maxlength="160"
              @input="emit('setNote', row.id, ($event.target as HTMLInputElement).value)"
            />
          </template>
          <el-button size="small" plain :icon="View" @click="emit('openOriginal', row.id)"
            >原文定位</el-button
          >
        </div>
      </template>
      <span v-else class="inspector-empty-hint">点击任意差异行在此处上下垂直对齐核对字符细节</span>
    </header>
    <div v-if="open && row" class="inspector-lanes" :style="{ height: `${height}px` }">
      <div class="inspector-lane left">
        <div class="lane-tag">
          <span class="file-letter">A</span>
          <button
            v-if="row.left"
            type="button"
            class="lane-copy"
            title="复制基准文字"
            @click="copySide('left')"
          >
            <el-icon><CopyDocument /></el-icon>
          </button>
        </div>
        <div class="lane-text">
          <template v-if="row.left">
            <span
              v-for="(sp, idx) in leftSpans"
              :key="idx"
              :class="`span-${sp.kind.toLowerCase()}`"
            >
              <template v-for="(piece, pIdx) in renderPieces(sp.text)" :key="pIdx"
                ><span v-if="piece.ws" class="ws-char" :class="piece.ws">{{ piece.text }}</span
                ><template v-else>{{ piece.text }}</template></template
              >
            </span>
          </template>
          <span v-else class="lane-empty">基准文件此处无对应内容</span>
        </div>
      </div>
      <div class="inspector-lane right">
        <div class="lane-tag">
          <span class="file-letter right">B</span>
          <button
            v-if="row.right"
            type="button"
            class="lane-copy"
            title="复制待审文字"
            @click="copySide('right')"
          >
            <el-icon><CopyDocument /></el-icon>
          </button>
        </div>
        <div class="lane-text">
          <template v-if="row.right">
            <span
              v-for="(sp, idx) in rightSpans"
              :key="idx"
              :class="`span-${sp.kind.toLowerCase()}`"
            >
              <template v-for="(piece, pIdx) in renderPieces(sp.text)" :key="pIdx"
                ><span v-if="piece.ws" class="ws-char" :class="piece.ws">{{ piece.text }}</span
                ><template v-else>{{ piece.text }}</template></template
              >
            </span>
          </template>
          <span v-else class="lane-empty">待审文件此处无对应内容</span>
        </div>
      </div>
    </div>
  </section>
</template>

<style scoped>
.diff-inspector {
  flex-shrink: 0;
  background: #fff;
  border-top: 1px solid #d5dfe6;
  display: flex;
  flex-direction: column;
  position: relative;
}
.inspector-resizer {
  height: 5px;
  cursor: row-resize;
  background: transparent;
  position: absolute;
  top: -3px;
  left: 0;
  right: 0;
  z-index: 4;
}
.inspector-resizer:hover {
  background: rgba(8, 124, 120, 0.35);
}
.inspector-bar {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  padding: 5px 12px;
  background: #f4f7f9;
  border-bottom: 1px solid #e4eaef;
  font-size: 12px;
}
.inspector-toggle {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  border: 0;
  background: transparent;
  color: #243b47;
  font-size: 12px;
  padding: 2px 4px;
}
.inspector-badge {
  font-size: 11px;
  padding: 1px 7px;
  border-radius: 4px;
  font-weight: 600;
}
.inspector-badge.insert {
  background: #e6f3ec;
  color: #2b7a57;
}
.inspector-badge.delete {
  background: #faeae7;
  color: #b24b42;
}
.inspector-badge.replace {
  background: #faf1dc;
  color: #9e7927;
}
.inspector-badge.equal {
  background: #ecf0f3;
  color: #657987;
}
.inspector-loc {
  font-size: 11px;
  color: #748794;
  max-width: 280px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.inspector-moved-pill {
  border: 1px solid #c9d8f0;
  background: #eef4fc;
  color: #355d99;
  font-size: 11px;
  padding: 2px 8px;
  border-radius: 10px;
}
.inspector-actions {
  margin-left: auto;
  display: flex;
  align-items: center;
  gap: 6px;
}
.inspector-note-input {
  width: 170px;
  height: 24px;
  padding: 0 8px;
  border: 1px solid #d5dfe6;
  border-radius: 4px;
  font-size: 11px;
  color: #243b47;
  background: #fff;
}
.inspector-note-input:focus {
  outline: none;
  border-color: #087c78;
}
.inspector-empty-hint {
  font-size: 11px;
  color: #8494a0;
}
.inspector-lanes {
  display: grid;
  grid-template-rows: 1fr 1fr;
  overflow: hidden;
  min-height: 0;
}
.inspector-lane {
  display: flex;
  align-items: stretch;
  min-height: 0;
  overflow: hidden;
}
.inspector-lane + .inspector-lane {
  border-top: 1px solid #e6edf1;
}
.inspector-lane.left {
  background: #fffdfb;
}
.inspector-lane.right {
  background: #fbfefd;
}
.lane-tag {
  width: 56px;
  flex-shrink: 0;
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 4px;
  background: #f7f9fb;
  border-right: 1px solid #e6edf1;
  padding: 4px;
}
.lane-tag .file-letter {
  width: 20px;
  height: 20px;
  font-size: 10px;
}
.lane-copy {
  border: 0;
  background: transparent;
  color: #7c8e9b;
  padding: 3px;
  border-radius: 4px;
  display: grid;
  place-items: center;
}
.lane-copy:hover {
  color: #087c78;
  background: #e6f2f0;
}
.lane-text {
  flex: 1;
  overflow: auto;
  padding: 7px 14px;
  font-size: 13px;
  line-height: 1.75;
  white-space: pre-wrap;
  word-break: break-word;
  font-family:
    'Cascadia Mono', 'JetBrains Mono', 'Consolas', 'Microsoft YaHei', ui-monospace, monospace;
}
.lane-empty {
  color: #a3b1bc;
  font-size: 12px;
  font-style: italic;
}
</style>
