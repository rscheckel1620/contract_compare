<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import type { Row, Task } from '../types'
import { typeLabels } from '../diff'
import OriginalPane from './OriginalPane.vue'

const props = withDefaults(
  defineProps<{ task: Task; rows: Row[]; initialRowId?: number; visible?: boolean }>(),
  { visible: true },
)
const emit = defineEmits<{ close: []; select: [id: number] }>()

const changes = computed(() => props.rows.filter((row) => row.type !== 'EQUAL'))
const selected = ref(props.initialRowId ?? changes.value[0]?.id)
const locationRequest = ref(0)
const sharedZoom = ref(1)
const syncZoom = ref(true)
const syncOriginalScroll = ref(false)
const scrollSyncSource = ref<'left' | 'right' | null>(null)
const scrollSyncRatio = ref<number | null>(null)

const row = computed(() => props.rows.find((row) => row.id === selected.value) || null)
const current = computed(() => changes.value.findIndex((row) => row.id === selected.value))

function collectNeighbors(rowIdx: number, name: 'left' | 'right') {
  let prefix = ''
  for (let i = rowIdx - 1; i >= 0 && prefix.length < 240; i--) {
    const t = props.rows[i]?.[name]?.text
    if (t) prefix = t + prefix
  }
  if (prefix.length > 240) prefix = prefix.slice(-240)
  let suffix = ''
  for (let i = rowIdx + 1; i < props.rows.length && suffix.length < 240; i++) {
    const t = props.rows[i]?.[name]?.text
    if (t) suffix += t
  }
  if (suffix.length > 240) suffix = suffix.slice(0, 240)
  return { prefix, suffix }
}

function resolvedSide(name: 'left' | 'right') {
  const cur = row.value
  if (!cur) return { side: null, anchors: [] as number[], neighbors: { prefix: '', suffix: '' } }
  const idx = props.rows.findIndex((r) => r.id === cur.id)
  const target = cur[name]
  const opposite = cur[name === 'left' ? 'right' : 'left']
  if (target) {
    const neighbors = idx >= 0 ? collectNeighbors(idx, name) : { prefix: '', suffix: '' }
    if (!opposite || target.spans.some((span) => span.kind !== 'EQUAL')) {
      return { side: target, anchors: [] as number[], neighbors }
    }
    let offset = 0
    const anchors: number[] = []
    for (const span of opposite.spans) {
      if (span.kind === 'EQUAL') offset += Array.from(span.text).length
      else anchors.push(offset)
    }
    return { side: target, anchors: [...new Set(anchors)], neighbors }
  }
  // Pure line deletion/insertion (STRICT / IGNORE_WHITESPACE):
  // anchor a gap caret to the end of the nearest preceding line (or start of the following line).
  if (idx < 0) return { side: null, anchors: [] as number[], neighbors: { prefix: '', suffix: '' } }
  for (let i = idx - 1; i >= 0; i--) {
    const neighbor = props.rows[i]?.[name]
    if (neighbor && neighbor.text.trim()) {
      const len = Array.from(neighbor.text).length
      return {
        side: {
          ...neighbor,
          spans: [{ kind: 'EQUAL' as const, start: 0, end: len, text: neighbor.text }],
        },
        anchors: [len],
        neighbors: collectNeighbors(i, name),
      }
    }
  }
  for (let i = idx + 1; i < props.rows.length; i++) {
    const neighbor = props.rows[i]?.[name]
    if (neighbor && neighbor.text.trim()) {
      const len = Array.from(neighbor.text).length
      return {
        side: {
          ...neighbor,
          spans: [{ kind: 'EQUAL' as const, start: 0, end: len, text: neighbor.text }],
        },
        anchors: [0],
        neighbors: collectNeighbors(i, name),
      }
    }
  }
  return { side: null, anchors: [] as number[], neighbors: { prefix: '', suffix: '' } }
}
const leftResolved = computed(() => resolvedSide('left'))
const rightResolved = computed(() => resolvedSide('right'))

const directoryStart = computed(() =>
  Math.max(0, Math.floor(Math.max(0, current.value) / 100) * 100),
)
const directoryRows = computed(() =>
  changes.value.slice(directoryStart.value, directoryStart.value + 100),
)

function choose(id: number) {
  scrollSyncSource.value = null
  scrollSyncRatio.value = null
  selected.value = id
  locationRequest.value++
  emit('select', id)
}

function move(offset: number) {
  const item =
    changes.value[Math.min(changes.value.length - 1, Math.max(0, current.value + offset))]
  if (item) choose(item.id)
}

function onPaneZoomChange(value: number) {
  if (syncZoom.value) sharedZoom.value = value
}

function onPaneScrollRatio(side: 'left' | 'right', ratio: number) {
  if (!syncOriginalScroll.value) return
  scrollSyncSource.value = side
  scrollSyncRatio.value = ratio
}

function keyboard(event: KeyboardEvent) {
  if (!props.visible) return
  if (event.key === 'Escape') {
    event.preventDefault()
    event.stopImmediatePropagation()
    emit('close')
    return
  }
  if (event.altKey && ['ArrowUp', 'ArrowDown'].includes(event.key)) {
    event.preventDefault()
    event.stopImmediatePropagation()
    move(event.key === 'ArrowUp' ? -1 : 1)
    return
  }
  if (event.key === 'F7') {
    event.preventDefault()
    event.stopImmediatePropagation()
    move(event.shiftKey ? -1 : 1)
  }
}

watch(
  () => props.initialRowId,
  (id) => {
    if (id !== undefined) choose(id)
  },
)

watch(
  () => props.visible,
  (open) => {
    if (open && props.initialRowId !== undefined) {
      selected.value = props.initialRowId
      locationRequest.value++
    }
  },
)

onMounted(() => window.addEventListener('keydown', keyboard, true))
onBeforeUnmount(() => window.removeEventListener('keydown', keyboard, true))
</script>

<template>
  <div
    v-show="visible"
    class="original-review-dialog original-review-overlay"
    role="dialog"
    aria-modal="true"
    aria-label="双栏原文核对"
  >
    <header class="original-review-header-bar">
      <div class="original-review-header">
        <div>
          <strong>原文核对</strong>
          <span :title="task.name">{{ task.name }}</span>
        </div>
        <div class="original-review-controls">
          <el-switch v-model="syncZoom" size="small" active-text="联动缩放" />
          <el-switch v-model="syncOriginalScroll" size="small" active-text="同步滚动" />
        </div>
        <div class="original-review-navigation">
          <el-button
            size="small"
            :disabled="!changes.length || current <= 0"
            aria-label="原文上一处差异"
            @click="move(-1)"
            >↑ 上一处</el-button
          >
          <strong>{{ current < 0 ? '—' : current + 1 }} / {{ changes.length }}</strong>
          <el-button
            size="small"
            :disabled="!changes.length || current === changes.length - 1"
            aria-label="原文下一处差异"
            @click="move(1)"
            >下一处 ↓</el-button
          >
          <el-button size="small" type="primary" plain aria-label="关闭原文核对" @click="emit('close')"
            >返回比对结果</el-button
          >
        </div>
      </div>
    </header>
    <div class="original-review-body">
      <aside class="original-review-directory" aria-label="原文差异目录">
        <div class="original-directory-heading">
          <strong>差异 {{ changes.length }}</strong>
          <small>点击后两侧自动定位 · 滚轮连续翻页</small>
        </div>
        <p v-if="!changes.length" class="muted">正文没有差异，可在右侧翻页核对原文。</p>
        <button
          v-for="(item, index) in directoryRows"
          :key="item.id"
          class="original-difference"
          :class="{ active: selected === item.id }"
          :aria-current="selected === item.id ? 'true' : undefined"
          @click="choose(item.id)"
        >
          <strong>{{ directoryStart + index + 1 }} · {{ typeLabels[item.type] }}</strong>
          <span v-for="name in ['left', 'right'] as const" :key="name" :class="name">
            <template v-if="item[name]?.spans.some((span) => span.kind !== 'EQUAL')">
              <small>{{ name === 'left' ? '原' : '新' }}</small>
              {{
                item[name]!.spans.filter((span) => span.kind !== 'EQUAL')
                  .map((span) => span.text)
                  .join(' … ')
                  .slice(0, 120)
              }}
            </template>
          </span>
        </button>
        <p class="original-shortcuts">
          F7 / Alt+↑↓ 切换差异<br />Ctrl+滚轮 缩放 · 支持选中复制
        </p>
        <div v-if="changes.length > 100" class="original-directory-pages">
          <el-button
            size="small"
            :disabled="directoryStart === 0"
            @click="choose(changes[directoryStart - 100]!.id)"
            >上一组</el-button
          >
          <el-button
            size="small"
            :disabled="directoryStart + 100 >= changes.length"
            @click="choose(changes[directoryStart + 100]!.id)"
            >下一组</el-button
          >
        </div>
      </aside>
      <div class="original-review-documents">
        <div class="original-change-context">
          <span v-if="row && row.type !== 'EQUAL'"
            >{{ typeLabels[row.type] }} · 红色为基准删除，绿色为待审新增，橙色竖标为另一侧删改位置</span
          >
          <span v-else>保留原文页面，支持连续滚动翻页、缩放与文字复制</span>
          <details v-if="row">
            <summary>查看本处差异文字</summary>
            <div class="original-context-columns">
              <p v-for="name in ['left', 'right'] as const" :key="name">
                <template v-if="row[name]"
                  ><span
                    v-for="(span, index) in row[name]!.spans"
                    :key="index"
                    :class="`span-${span.kind.toLowerCase()}`"
                    >{{ span.text }}</span
                  ></template
                >
                <template v-else>此侧无对应文字</template>
              </p>
            </div>
          </details>
        </div>
        <div class="original-pair">
          <OriginalPane
            :file-id="task.leftFileId"
            :filename="task.leftFilename"
            :format="task.leftFormat"
            :target="leftResolved.side"
            tone="left"
            :encoding="task.configuration?.leftTextEncoding"
            :context-anchors="leftResolved.anchors"
            :neighbors="leftResolved.neighbors"
            :location-request="locationRequest"
            :external-zoom="syncZoom ? sharedZoom : undefined"
            :external-scroll-ratio="
              syncOriginalScroll && scrollSyncSource === 'right' ? scrollSyncRatio : null
            "
            @zoom-change="onPaneZoomChange"
            @scroll-ratio="(r) => onPaneScrollRatio('left', r)"
          />
          <OriginalPane
            :file-id="task.rightFileId"
            :filename="task.rightFilename"
            :format="task.rightFormat"
            :target="rightResolved.side"
            tone="right"
            :encoding="task.configuration?.rightTextEncoding"
            :context-anchors="rightResolved.anchors"
            :neighbors="rightResolved.neighbors"
            :location-request="locationRequest"
            :external-zoom="syncZoom ? sharedZoom : undefined"
            :external-scroll-ratio="
              syncOriginalScroll && scrollSyncSource === 'left' ? scrollSyncRatio : null
            "
            @zoom-change="onPaneZoomChange"
            @scroll-ratio="(r) => onPaneScrollRatio('right', r)"
          />
        </div>
      </div>
    </div>
  </div>
</template>
