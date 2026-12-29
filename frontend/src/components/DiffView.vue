<script setup lang="ts">
import {
  computed,
  defineAsyncComponent,
  nextTick,
  onMounted,
  onUnmounted,
  ref,
  watch,
} from 'vue'
import {
  ArrowUp,
  ArrowDown,
  Search,
  List,
  View,
  QuestionFilled,
  UploadFilled,
} from '@element-plus/icons-vue'
import type { Result, Task, Side, CompareOptionPayload } from '../types'
import {
  buildDisplayItems,
  collectFindMatches,
  detectMovedHints,
  formatDiffSummary,
  lowConfidenceRegions,
  type DisplayItem,
} from '../diff'
import {
  loadTaskReviews,
  saveTaskReviews,
  summarizeReviews,
  type ReviewStatus,
  type TaskReviewMap,
} from '../reviewStore'
import { api, post } from '../api'
import { ElMessage } from 'element-plus'
import DiffCell from './DiffCell.vue'
import ResultOverview from './ResultOverview.vue'
import DiffMinimap from './DiffMinimap.vue'
import DiffOutline from './DiffOutline.vue'
import DiffInspector from './DiffInspector.vue'

const PdfPreview = defineAsyncComponent(() => import('./PdfPreview.vue'))
const SourceReview = defineAsyncComponent(() => import('./SourceReview.vue'))

const props = defineProps<{
  result: Result
  task: Task
  recomparing?: boolean
}>()
const emit = defineEmits<{
  rename: []
  delete: []
  recompare: [options: { swap?: boolean; mode?: string; options?: CompareOptionPayload }]
  replaceSide: [side: 'left' | 'right', file: File]
}>()

// View & reading preferences
const onlyChanges = ref(props.task.mode === 'CONTENT' && props.result.summary.total > 0)
const preserveParagraphs = ref(props.task.mode === 'CONTENT')
const showWhitespace = ref(props.task.mode === 'STRICT')
const differenceType = ref('ALL')
const reviewFilter = ref<'ALL' | 'PENDING' | 'CONFIRMED' | 'FLAGGED'>('ALL')
const search = ref('')
const filterBySearch = ref(false)
const activeMatchIdx = ref(-1)
const current = ref(-1)
const selectedRowId = ref<number | null>(null)
const reporting = ref(false)
const syncScroll = ref(true)
const leftWidth = ref(50)
const directoryOpen = ref(typeof window !== 'undefined' ? window.innerWidth >= 1280 : false)
const inspectorOpen = ref(props.result.summary.total > 0)
const shortcutsOpen = ref(false)
const reviewOpen = ref(false)
const reviewPage = ref(1)
const expandedRowIds = ref<Set<number>>(new Set())

// Original Review state (unmounts cleanly on close to release PDF.js workers & GPU canvas memory;
// backend PreviewService LRU cache makes reopening near-instant)
const sourceReviewOpen = ref(false)
const sourceReviewRow = ref<number>()
const pendingReturnRowId = ref<number | null>(null)

// Drag-over state for single-side quick file replacement
const dropSide = ref<'left' | 'right' | null>(null)

// DOM refs
const frame = ref<HTMLElement | null>(null)
const scrollContainer = ref<HTMLElement | null>(null)
const leftPaneEl = ref<HTMLElement | null>(null)
const rightPaneEl = ref<HTMLElement | null>(null)
const searchInputRef = ref<{ focus?: () => void } | null>(null)

// Per-task review annotations (persisted in localStorage)
const reviewMap = ref<TaskReviewMap>(loadTaskReviews(props.task.id))

// Virtual scrolling state (engaged automatically when displayItems > VIRTUAL_THRESHOLD)
const VIRTUAL_THRESHOLD = 150
const DEFAULT_ROW_HEIGHT = 76
const FOLD_HEIGHT = 34
const OVERSCAN = 10
const scrollTop = ref(0)
const viewportHeight = ref(600)
const measuredHeights = new Map<string, number>()
const heightVersion = ref(0)

const threshold = computed(() => props.result.ocrConfidenceThreshold ?? 0.9)
const reviewRegions = computed(() => lowConfidenceRegions(props.result.rows, threshold.value))
const recognitionUsed = computed(
  () =>
    Object.keys(props.result.leftModelHashes ?? {}).length +
      Object.keys(props.result.rightModelHashes ?? {}).length >
    0,
)
const movedHints = computed(() => detectMovedHints(props.result.rows))

const allChangeIds = computed(() =>
  props.result.rows.filter((r) => r.type !== 'EQUAL').map((r) => r.id),
)
const reviewStats = computed(() => summarizeReviews(allChangeIds.value, reviewMap.value))

const built = computed(() =>
  buildDisplayItems({
    allRows: props.result.rows,
    onlyChanges: onlyChanges.value,
    differenceType: differenceType.value,
    reviewFilter: reviewFilter.value,
    reviewStates: reviewMap.value,
    search: search.value,
    filterBySearch: filterBySearch.value,
    contextRadius: props.task.mode === 'CONTENT' ? 0 : 1,
    expandedRowIds: expandedRowIds.value,
    preserveParagraphs: preserveParagraphs.value,
  }),
)

const displayItems = computed(() => built.value.items)
const visibleRows = computed(() => built.value.visibleRows)
const changes = computed(() => built.value.changes)

const findMatches = computed(() =>
  collectFindMatches(visibleRows.value, search.value, preserveParagraphs.value),
)

const activeFindMatch = computed(() =>
  activeMatchIdx.value >= 0 && activeMatchIdx.value < findMatches.value.length
    ? findMatches.value[activeMatchIdx.value]!
    : null,
)

// Virtualization layout metrics
const useVirtual = computed(() => displayItems.value.length > VIRTUAL_THRESHOLD)

const layoutMetrics = computed(() => {
  // Touch heightVersion so re-measurement updates offsets
  void heightVersion.value
  const items = displayItems.value
  const offsets = new Float64Array(items.length + 1)
  let y = 0
  for (let i = 0; i < items.length; i++) {
    offsets[i] = y
    const item = items[i]!
    const h =
      measuredHeights.get(item.key) ??
      (item.kind === 'fold' ? FOLD_HEIGHT : DEFAULT_ROW_HEIGHT)
    y += h
  }
  offsets[items.length] = y
  return { offsets, totalHeight: y }
})

const virtualRange = computed(() => {
  const items = displayItems.value
  if (!useVirtual.value) {
    return { start: 0, end: items.length, topPad: 0, bottomPad: 0 }
  }
  const { offsets, totalHeight } = layoutMetrics.value
  const top = scrollTop.value
  const bottom = top + viewportHeight.value
  // Binary search start index
  let lo = 0
  let hi = items.length
  while (lo < hi) {
    const mid = (lo + hi) >>> 1
    if (offsets[mid + 1]! < top) lo = mid + 1
    else hi = mid
  }
  const start = Math.max(0, lo - OVERSCAN)
  let end = lo
  while (end < items.length && offsets[end]! < bottom) end++
  end = Math.min(items.length, end + OVERSCAN)
  return {
    start,
    end,
    topPad: offsets[start]!,
    bottomPad: Math.max(0, totalHeight - offsets[end]!),
  }
})

const renderedItems = computed(() =>
  displayItems.value.slice(virtualRange.value.start, virtualRange.value.end),
)

const viewportTopRatio = computed(() => {
  const total = layoutMetrics.value.totalHeight
  if (!total) return 0
  return Math.max(0, Math.min(1, scrollTop.value / total))
})

const viewportHeightRatio = computed(() => {
  const total = layoutMetrics.value.totalHeight
  if (!total) return 1
  return Math.max(0.04, Math.min(1, viewportHeight.value / total))
})

const selectedRow = computed(() => {
  if (selectedRowId.value != null) {
    const found = props.result.rows.find((r) => r.id === selectedRowId.value)
    if (found) return found
  }
  if (current.value >= 0 && changes.value[current.value]) return changes.value[current.value]!
  return changes.value[0] ?? null
})

const selectedChangeNumber = computed(() => {
  if (!selectedRow.value || selectedRow.value.type === 'EQUAL') return 0
  const idx = changes.value.findIndex((r) => r.id === selectedRow.value!.id)
  return idx >= 0 ? idx + 1 : 0
})

function measureRendered() {
  const container = syncScroll.value ? scrollContainer.value : leftPaneEl.value
  if (!container) return
  if (container.clientHeight > 0) viewportHeight.value = container.clientHeight
  if (!useVirtual.value) return
  let changed = false
  const nodes = container.querySelectorAll<HTMLElement>('[data-item-key]')
  nodes.forEach((node) => {
    const key = node.dataset.itemKey
    if (!key) return
    const h = node.getBoundingClientRect().height
    if (h > 0 && Math.abs((measuredHeights.get(key) ?? 0) - h) > 1) {
      measuredHeights.set(key, h)
      changed = true
    }
  })
  if (changed) heightVersion.value++
}

let scrollRaf = 0
function onMainScroll(event: Event) {
  const el = event.target as HTMLElement
  if (scrollRaf) cancelAnimationFrame(scrollRaf)
  scrollRaf = requestAnimationFrame(() => {
    scrollTop.value = el.scrollTop
    viewportHeight.value = el.clientHeight || viewportHeight.value
  })
}

function openOriginal(rowId?: number) {
  const targetId =
    rowId ?? selectedRowId.value ?? changes.value[Math.max(0, current.value)]?.id
  sourceReviewRow.value = targetId
  pendingReturnRowId.value = null
  sourceReviewOpen.value = true
}

function closeOriginal() {
  sourceReviewOpen.value = false
  const returnId = pendingReturnRowId.value
  pendingReturnRowId.value = null
  if (returnId != null) {
    const index = changes.value.findIndex((row) => row.id === returnId)
    if (index >= 0) void jumpTo(index)
  }
}

function selectOriginal(rowId: number) {
  // Defer scrolling the background diff list until Original Review closes to avoid
  // double main-thread layout thrashing during PDF canvas rendering.
  selectedRowId.value = rowId
  const index = changes.value.findIndex((row) => row.id === rowId)
  if (index >= 0) current.value = index
  if (sourceReviewOpen.value) {
    pendingReturnRowId.value = rowId
  } else if (index >= 0) {
    void jumpTo(index)
  }
}

function setRowReviewStatus(rowId: number, status: ReviewStatus) {
  const prev = reviewMap.value[rowId]
  reviewMap.value = {
    ...reviewMap.value,
    [rowId]: {
      status,
      note: prev?.note ?? '',
      updatedAt: new Date().toISOString(),
    },
  }
  saveTaskReviews(props.task.id, reviewMap.value)
}

function cycleRowStatus(rowId: number) {
  const cur = reviewMap.value[rowId]?.status ?? 'pending'
  const next: ReviewStatus =
    cur === 'pending' ? 'confirmed' : cur === 'confirmed' ? 'flagged' : 'pending'
  setRowReviewStatus(rowId, next)
}

function setRowReviewNote(rowId: number, note: string) {
  const prev = reviewMap.value[rowId]
  reviewMap.value = {
    ...reviewMap.value,
    [rowId]: {
      status: prev?.status ?? 'pending',
      note,
      updatedAt: new Date().toISOString(),
    },
  }
  saveTaskReviews(props.task.id, reviewMap.value)
}

function expandFold(item: Extract<DisplayItem, { kind: 'fold' }>, mode: 'all' | 'top' | 'bottom') {
  const next = new Set(expandedRowIds.value)
  if (mode === 'all') {
    item.hiddenRowIds.forEach((id) => next.add(id))
  } else if (mode === 'top') {
    item.hiddenRowIds.slice(0, 3).forEach((id) => next.add(id))
  } else {
    item.hiddenRowIds.slice(-3).forEach((id) => next.add(id))
  }
  expandedRowIds.value = next
}

function selectRow(rowId: number) {
  selectedRowId.value = rowId
  const idx = changes.value.findIndex((r) => r.id === rowId)
  if (idx >= 0) current.value = idx
}

async function scrollToDisplayIndex(itemIndex: number, rowId?: number) {
  if (itemIndex < 0 || itemIndex >= displayItems.value.length) return
  const targetOffset = layoutMetrics.value.offsets[itemIndex] ?? 0
  const panes = syncScroll.value
    ? [scrollContainer.value].filter((p): p is HTMLElement => !!p)
    : [leftPaneEl.value, rightPaneEl.value].filter((p): p is HTMLElement => !!p)

  if (useVirtual.value) {
    const centered = Math.max(0, targetOffset - viewportHeight.value * 0.35)
    for (const pane of panes) pane.scrollTop = centered
    scrollTop.value = centered
    await nextTick()
  }
  if (rowId != null) {
    await nextTick()
    for (const prefix of syncScroll.value ? ['row'] : ['left-row', 'right-row']) {
      const target = document.getElementById(`${prefix}-${rowId}`)
      const pane = target?.closest<HTMLElement>('.diff-scroll, .independent-pane')
      if (target && pane) {
        pane.scrollTop +=
          target.getBoundingClientRect().top -
          pane.getBoundingClientRect().top -
          (pane.clientHeight - target.clientHeight) / 2
      }
    }
    if (syncScroll.value && scrollContainer.value) {
      scrollTop.value = scrollContainer.value.scrollTop
    }
  }
}

async function jumpToRowId(rowId: number) {
  selectedRowId.value = rowId
  let itemIdx = displayItems.value.findIndex((it) => it.kind === 'row' && it.row.id === rowId)
  if (itemIdx < 0) {
    // Reveal if hidden inside a fold
    const next = new Set(expandedRowIds.value)
    next.add(rowId)
    expandedRowIds.value = next
    await nextTick()
    itemIdx = displayItems.value.findIndex((it) => it.kind === 'row' && it.row.id === rowId)
  }
  const changeIdx = changes.value.findIndex((r) => r.id === rowId)
  if (changeIdx >= 0) current.value = changeIdx
  if (itemIdx >= 0) await scrollToDisplayIndex(itemIdx, rowId)
}

async function jumpTo(index: number) {
  if (!changes.value.length) return
  current.value = Math.min(changes.value.length - 1, Math.max(0, index))
  const id = changes.value[current.value]!.id
  selectedRowId.value = id
  const itemIdx = displayItems.value.findIndex((it) => it.kind === 'row' && it.row.id === id)
  await scrollToDisplayIndex(itemIdx, id)
}

async function jump(direction: number) {
  if (!changes.value.length) return
  if (current.value < 0) {
    await jumpTo(direction > 0 ? 0 : changes.value.length - 1)
    return
  }
  const target = current.value + direction
  if (target < 0) {
    ElMessage.info('已是第一处差异')
    return
  }
  if (target >= changes.value.length) {
    ElMessage.info('已是最后一处差异')
    return
  }
  await jumpTo(target)
}

function jumpByMinimapRatio(ratio: number) {
  const total = layoutMetrics.value.totalHeight
  const panes = syncScroll.value
    ? [scrollContainer.value].filter((p): p is HTMLElement => !!p)
    : [leftPaneEl.value, rightPaneEl.value].filter((p): p is HTMLElement => !!p)
  const targetTop = Math.max(0, ratio * total - viewportHeight.value / 2)
  for (const pane of panes) pane.scrollTop = targetTop
  scrollTop.value = targetTop
}

async function jumpToMatch(direction: number) {
  if (!findMatches.value.length) return
  const next =
    activeMatchIdx.value < 0
      ? direction > 0
        ? 0
        : findMatches.value.length - 1
      : (activeMatchIdx.value + direction + findMatches.value.length) % findMatches.value.length
  activeMatchIdx.value = next
  const match = findMatches.value[next]!
  await jumpToRowId(match.rowId)
}

function resize(event: PointerEvent) {
  const handle = event.currentTarget as HTMLElement
  if (event.type === 'pointermove' && !handle.hasPointerCapture(event.pointerId)) return
  if (event.type === 'pointerdown') {
    event.preventDefault()
    handle.setPointerCapture(event.pointerId)
  }
  const bounds = frame.value?.getBoundingClientRect()
  if (bounds)
    leftWidth.value = Math.round(
      Math.max(30, Math.min(70, ((event.clientX - bounds.left) / bounds.width) * 100)),
    )
}

function resizeKey(event: KeyboardEvent) {
  if (['ArrowLeft', 'ArrowRight', 'Home'].includes(event.key)) {
    event.preventDefault()
    leftWidth.value =
      event.key === 'Home'
        ? 50
        : Math.max(30, Math.min(70, leftWidth.value + (event.key === 'ArrowLeft' ? -5 : 5)))
  }
}

function onHeadingDragOver(side: 'left' | 'right', event: DragEvent) {
  if (event.dataTransfer?.types.includes('Files')) {
    event.preventDefault()
    dropSide.value = side
  }
}

function onHeadingDrop(side: 'left' | 'right', event: DragEvent) {
  event.preventDefault()
  dropSide.value = null
  const file = event.dataTransfer?.files?.[0]
  if (file) emit('replaceSide', side, file)
}

async function exportHtml() {
  reporting.value = true
  try {
    let report = await post<{ id: string; status: string }>(
      `/comparisons/${props.task.id}/reports`,
      { format: 'HTML' },
    )
    for (let n = 0; n < 60 && report.status !== 'READY'; n++) {
      if (report.status === 'FAILED') throw new Error('报告生成失败，请重试')
      await new Promise((resolve) => setTimeout(resolve, 2000))
      report = await api(`/reports/${report.id}`)
    }
    if (report.status !== 'READY') throw new Error('报告仍在生成，请稍后再次导出')
    const link = document.createElement('a')
    link.href = `/api/v1/reports/${report.id}/content`
    link.download = `comparison-${props.task.id}.html`
    link.click()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '导出失败')
  } finally {
    reporting.value = false
  }
}

const preview = ref<{ side: 'left' | 'right'; source: Side | null } | null>(null)
const previewLocations = computed(() => [
  ...new Map(
    (preview.value?.source?.sourceRanges ?? []).map((range) => [
      `${range.source.page}-${range.source.location}`,
      range,
    ]),
  ).values(),
])
const previewFormat = computed(() =>
  preview.value?.side === 'left' ? props.task.leftFormat : props.task.rightFormat,
)
const previewUrl = computed(
  () =>
    `/api/v1/files/${preview.value?.side === 'left' ? props.task.leftFileId : props.task.rightFileId}/content`,
)

function selectReview(side: 'left' | 'right', source: Side) {
  reviewOpen.value = false
  preview.value = { side, source }
}

function download() {
  const url = URL.createObjectURL(
    new Blob([JSON.stringify({ task: props.task, ...props.result }, null, 2)], {
      type: 'application/json',
    }),
  )
  const link = document.createElement('a')
  link.href = url
  link.download = `comparison-${props.task.id}.json`
  link.click()
  URL.revokeObjectURL(url)
}

// Keep search match index in sync
watch([search, findMatches], () => {
  if (!search.value.trim() || !findMatches.value.length) {
    activeMatchIdx.value = -1
  } else if (activeMatchIdx.value < 0 || activeMatchIdx.value >= findMatches.value.length) {
    activeMatchIdx.value = 0
  }
})

// Reset task-local state when switching tasks
watch(
  () => props.task.id,
  (newId) => {
    onlyChanges.value = props.task.mode === 'CONTENT' && props.result.summary.total > 0
    preserveParagraphs.value = props.task.mode === 'CONTENT'
    showWhitespace.value = props.task.mode === 'STRICT'
    differenceType.value = 'ALL'
    reviewFilter.value = 'ALL'
    search.value = ''
    activeMatchIdx.value = -1
    current.value = -1
    selectedRowId.value = null
    expandedRowIds.value = new Set()
    measuredHeights.clear()
    heightVersion.value++
    scrollTop.value = 0
    sourceReviewOpen.value = false
    pendingReturnRowId.value = null
    inspectorOpen.value = props.result.summary.total > 0
    reviewMap.value = loadTaskReviews(newId)
  },
)

watch([onlyChanges, differenceType, reviewFilter, filterBySearch], () => {
  current.value = -1
  measuredHeights.clear()
  heightVersion.value++
  void nextTick(measureRendered)
})

watch(renderedItems, () => void nextTick(measureRendered), { flush: 'post' })

watch(syncScroll, async () => {
  const oldPane = frame.value?.querySelector('.diff-scroll, .independent-pane')
  const top = oldPane?.getBoundingClientRect().top ?? 0
  const anchor = [...(oldPane?.querySelectorAll<HTMLElement>('[data-row-id]') ?? [])].find(
    (row) => row.getBoundingClientRect().bottom > top,
  )?.dataset.rowId
  await nextTick()
  measureRendered()
  if (!anchor) return
  for (const pane of frame.value?.querySelectorAll<HTMLElement>(
    '.diff-scroll, .independent-pane',
  ) ?? []) {
    const target = pane.querySelector<HTMLElement>(`[data-row-id="${anchor}"]`)
    if (target)
      pane.scrollTop += target.getBoundingClientRect().top - pane.getBoundingClientRect().top
  }
})

async function copySummary(onlyFlagged: boolean) {
  const text = formatDiffSummary(props.task, props.result, reviewMap.value, onlyFlagged)
  try {
    if (navigator.clipboard?.writeText) {
      await navigator.clipboard.writeText(text)
    } else {
      const ta = document.createElement('textarea')
      ta.value = text
      ta.style.position = 'fixed'
      ta.style.opacity = '0'
      document.body.appendChild(ta)
      ta.select()
      document.execCommand('copy')
      document.body.removeChild(ta)
    }
    ElMessage.success(onlyFlagged ? '已复制待复核差异清单到剪贴板' : '已复制差异清单到剪贴板')
  } catch {
    ElMessage.error('复制失败，请检查浏览器剪贴板权限')
  }
}

function isTypingTarget(target: EventTarget | null) {
  if (!(target instanceof HTMLElement)) return false
  const tag = target.tagName
  return tag === 'INPUT' || tag === 'TEXTAREA' || target.isContentEditable
}

function keyboard(event: KeyboardEvent) {
  if (sourceReviewOpen.value) {
    if (event.key === 'Escape') {
      event.preventDefault()
      sourceReviewOpen.value = false
    }
    return
  }
  if ((event.ctrlKey || event.metaKey) && event.key.toLowerCase() === 'f') {
    event.preventDefault()
    searchInputRef.value?.focus?.()
    return
  }
  if ((event.ctrlKey || event.metaKey) && event.key.toLowerCase() === 'd') {
    event.preventDefault()
    directoryOpen.value = !directoryOpen.value
    return
  }
  if ((event.ctrlKey || event.metaKey) && event.key.toLowerCase() === 'i') {
    event.preventDefault()
    inspectorOpen.value = !inspectorOpen.value
    return
  }
  if ((event.ctrlKey || event.metaKey) && event.key.toLowerCase() === 'o') {
    event.preventDefault()
    openOriginal()
    return
  }
  if (event.altKey && ['ArrowUp', 'ArrowDown'].includes(event.key)) {
    event.preventDefault()
    void jump(event.key === 'ArrowUp' ? -1 : 1)
    return
  }
  if (event.key === 'F7') {
    event.preventDefault()
    void jump(event.shiftKey ? -1 : 1)
    return
  }
  if (isTypingTarget(event.target)) return
  if (event.key === 'j' || event.key === 'n') {
    event.preventDefault()
    void jump(1)
  } else if (event.key === 'k' || event.key === 'p') {
    event.preventDefault()
    void jump(-1)
  } else if (event.key === ' ') {
    const targetRow = selectedRow.value
    if (targetRow && targetRow.type !== 'EQUAL') {
      event.preventDefault()
      const cur = reviewMap.value[targetRow.id]?.status ?? 'pending'
      setRowReviewStatus(targetRow.id, cur === 'confirmed' ? 'pending' : 'confirmed')
    }
  } else if (event.key === '?') {
    event.preventDefault()
    shortcutsOpen.value = !shortcutsOpen.value
  }
}

let resizeObserver: ResizeObserver | null = null
onMounted(() => {
  window.addEventListener('keydown', keyboard)
  void nextTick(measureRendered)
  if (typeof ResizeObserver !== 'undefined' && frame.value) {
    resizeObserver = new ResizeObserver(() => measureRendered())
    resizeObserver.observe(frame.value)
  }
})
onUnmounted(() => {
  window.removeEventListener('keydown', keyboard)
  if (scrollRaf) cancelAnimationFrame(scrollRaf)
  resizeObserver?.disconnect()
})
</script>

<template>
  <section class="result-view workbench-result">
    <ResultOverview
      :task="task"
      :result="result"
      :reporting="reporting"
      :recognition-used="recognitionUsed"
      :low-confidence="reviewRegions.length"
      :difference-type="differenceType"
      :review-stats="reviewStats"
      :recomparing="recomparing"
      @update:difference-type="(v) => (differenceType = v)"
      @export="exportHtml"
      @download="download"
      @copy-summary="copySummary"
      @rename="emit('rename')"
      @delete="emit('delete')"
      @recompare="(opts) => emit('recompare', opts)"
      @preview="
        (side, source) => {
          preview = { side, source }
        }
      "
    />

    <template v-if="task.mode !== 'CONTENT' && result.warnings.length">
      <div class="compact-alerts">
        <el-alert
          v-for="warning in result.warnings"
          :key="warning"
          :title="warning"
          type="warning"
          show-icon
          :closable="false"
        />
      </div>
    </template>
    <div v-if="result.summary.total === 0" class="compact-alerts">
      <el-alert
        :title="
          task.mode === 'CONTENT'
            ? recognitionUsed
              ? '识别到的正文未发现差异，请结合原件核对识别质量。'
              : '已提取的可见正文未发现内容差异。隐藏文字与页码已单独列出。'
            : result.warnings.length
              ? '未发现已提取文字的差异；存在提取或识别提示，请结合原件核对。'
              : '在当前规则与已提取文字范围内，未发现文本差异。'
        "
        :type="
          task.mode === 'CONTENT'
            ? recognitionUsed
              ? 'warning'
              : 'success'
            : result.warnings.length
              ? 'warning'
              : 'success'
        "
        show-icon
        :closable="false"
      />
    </div>

    <div class="diff-toolbar workbench-toolbar">
      <div class="toolbar-group">
        <el-radio-group v-model="onlyChanges" aria-label="阅读模式" size="small">
          <el-radio-button :value="true">聚焦修改</el-radio-button>
          <el-radio-button :value="false">阅读全文</el-radio-button>
        </el-radio-group>
        <el-switch v-model="syncScroll" size="small" active-text="同步滚动" aria-label="同步滚动" />
        <el-tooltip
          v-if="task.mode === 'CONTENT'"
          content="按原文档自然段落与换行展示正文（不改变比对结果）"
          placement="bottom"
        >
          <el-button
            size="small"
            :type="preserveParagraphs ? 'primary' : 'default'"
            :plain="!preserveParagraphs"
            @click="preserveParagraphs = !preserveParagraphs"
            >自然段落</el-button
          >
        </el-tooltip>
        <el-tooltip content="显示空格(·)、全角空格(□)、制表符(→)与换行(↵)" placement="bottom">
          <el-button
            size="small"
            :type="showWhitespace ? 'primary' : 'default'"
            :plain="!showWhitespace"
            @click="showWhitespace = !showWhitespace"
            >空白显形</el-button
          >
        </el-tooltip>
      </div>

      <div class="toolbar-divider" />

      <div class="toolbar-group toolbar-search">
        <el-select v-model="differenceType" size="small" aria-label="差异类型" style="width: 96px">
          <el-option value="ALL" label="全部类型" />
          <el-option value="INSERT" label="新增" />
          <el-option value="DELETE" label="删除" />
          <el-option value="REPLACE" label="修改" />
        </el-select>
        <div class="find-group">
          <el-input
            ref="searchInputRef"
            v-model="search"
            size="small"
            :prefix-icon="Search"
            placeholder="在两侧查找文字"
            clearable
            class="search-box"
            aria-label="在两侧查找文字"
            @keydown.enter.exact.prevent="jumpToMatch(1)"
            @keydown.shift.enter.prevent="jumpToMatch(-1)"
          />
          <template v-if="search.trim()">
            <span class="find-count">
              {{ findMatches.length ? `${activeMatchIdx + 1}/${findMatches.length}` : '0/0' }}
            </span>
            <el-button
              size="small"
              :icon="ArrowUp"
              :disabled="!findMatches.length"
              aria-label="上一个匹配"
              @click="jumpToMatch(-1)"
            />
            <el-button
              size="small"
              :icon="ArrowDown"
              :disabled="!findMatches.length"
              aria-label="下一个匹配"
              @click="jumpToMatch(1)"
            />
            <el-button
              size="small"
              :type="filterBySearch ? 'primary' : 'default'"
              :plain="!filterBySearch"
              title="切换仅显示包含关键词的行"
              @click="filterBySearch = !filterBySearch"
              >仅看匹配</el-button
            >
          </template>
        </div>
      </div>

      <div class="toolbar-group toolbar-right">
        <el-button
          size="small"
          :type="directoryOpen ? 'primary' : 'default'"
          :plain="!directoryOpen"
          :icon="List"
          title="展开或收起差异目录面板 (Ctrl+D)"
          @click="directoryOpen = !directoryOpen"
          >差异目录</el-button
        >
        <el-button
          size="small"
          type="primary"
          plain
          :icon="View"
          title="在原文页面中定位差异 (Ctrl+O)"
          @click="openOriginal()"
          >原文核对</el-button
        >
        <el-button
          v-if="reviewRegions.length"
          size="small"
          type="warning"
          plain
          @click="reviewOpen = true"
          >需核对 {{ reviewRegions.length }}</el-button
        >
        <el-button
          v-else
          size="small"
          disabled
          @click="reviewOpen = true"
          >需核对 0</el-button
        >
        <div class="diff-navigation">
          <span title="当前差异序号">{{ current < 0 ? '—' : current + 1 }} / {{ changes.length }}</span>
          <el-button
            size="small"
            :icon="ArrowUp"
            :disabled="!changes.length || current === 0"
            aria-label="上一处差异"
            title="上一处差异 (Shift+F7 / Alt+↑)"
            @click="jump(-1)"
          />
          <el-button
            size="small"
            :icon="ArrowDown"
            :disabled="!changes.length || current === changes.length - 1"
            aria-label="下一处差异"
            title="下一处差异 (F7 / Alt+↓)"
            @click="jump(1)"
          />
        </div>
        <el-button
          size="small"
          text
          :icon="QuestionFilled"
          aria-label="快捷键说明"
          title="快捷键说明 (?)"
          @click="shortcutsOpen = true"
        />
      </div>
    </div>

    <div class="workbench-body">
      <DiffOutline
        v-if="directoryOpen"
        :changes="changes"
        :selected-row-id="selectedRow?.id ?? null"
        :review-map="reviewMap"
        :review-filter="reviewFilter"
        :review-stats="reviewStats"
        @update:review-filter="(v) => (reviewFilter = v)"
        @select="(idx) => void jumpTo(idx)"
        @cycle-status="cycleRowStatus"
        @close="directoryOpen = false"
      />

      <div
        ref="frame"
        class="diff-frame workbench-frame"
        :class="{ 'content-flow': task.mode === 'CONTENT' }"
        :style="{
          '--left-column': `${leftWidth}%`,
          '--right-column': `${100 - leftWidth}%`,
          '--left-ratio': String(leftWidth / 100),
        }"
      >
        <div class="document-headings">
          <div
            class="doc-heading-cell"
            :class="{ 'drop-active': dropSide === 'left' }"
            @dragover="onHeadingDragOver('left', $event)"
            @dragleave="dropSide = null"
            @drop="onHeadingDrop('left', $event)"
          >
            <span class="file-letter">A</span>
            <strong :title="`${task.leftFilename}（可拖入新文件替换基准侧重比）`">{{
              task.leftFilename
            }}</strong>
            <span v-if="dropSide === 'left'" class="drop-replace-hint"
              ><el-icon><UploadFilled /></el-icon> 释放以替换基准文件重比</span
            >
            <el-button v-else text size="small" @click="openOriginal()">核对原件</el-button>
          </div>
          <div
            class="doc-heading-cell"
            :class="{ 'drop-active': dropSide === 'right' }"
            @dragover="onHeadingDragOver('right', $event)"
            @dragleave="dropSide = null"
            @drop="onHeadingDrop('right', $event)"
          >
            <span class="file-letter right">B</span>
            <strong :title="`${task.rightFilename}（可拖入新文件替换待审侧重比）`">{{
              task.rightFilename
            }}</strong>
            <span v-if="dropSide === 'right'" class="drop-replace-hint"
              ><el-icon><UploadFilled /></el-icon> 释放以替换待审文件重比</span
            >
            <el-button v-else text size="small" @click="openOriginal()">核对原件</el-button>
          </div>
        </div>

        <div class="diff-body-wrap">
          <div
            v-if="syncScroll"
            ref="scrollContainer"
            class="diff-scroll workbench-scroll"
            aria-label="双栏差异结果"
            @scroll="onMainScroll"
          >
            <div v-if="!displayItems.length" class="empty-inline">没有符合筛选条件的内容</div>
            <div
              v-if="virtualRange.topPad > 0"
              class="virtual-spacer"
              :style="{ height: `${virtualRange.topPad}px` }"
            />
            <template v-for="item in renderedItems" :key="item.key">
              <div v-if="item.kind === 'fold'" :data-item-key="item.key" class="fold-bar">
                <span>未变化正文 {{ item.hiddenCount }} 段（约 {{ item.charCount }} 字）</span>
                <div class="fold-actions">
                  <button
                    v-if="item.hiddenCount > 3"
                    type="button"
                    @click="expandFold(item, 'top')"
                  >
                    ↓ 展开上方 3 段
                  </button>
                  <button type="button" class="primary" @click="expandFold(item, 'all')">
                    展开全部 {{ item.hiddenCount }} 段
                  </button>
                  <button
                    v-if="item.hiddenCount > 3"
                    type="button"
                    @click="expandFold(item, 'bottom')"
                  >
                    ↑ 展开下方 3 段
                  </button>
                </div>
              </div>
              <div
                v-else
                :id="`row-${item.row.id}`"
                :data-row-id="item.row.id"
                :data-item-key="item.key"
                class="diff-row"
                :class="[
                  item.row.type.toLowerCase(),
                  reviewMap[item.row.id]?.status || '',
                  {
                    selected:
                      selectedRowId === item.row.id || changes[current]?.id === item.row.id,
                  },
                ]"
                @click="selectRow(item.row.id)"
              >
                <DiffCell
                  v-for="sideName in ['left', 'right'] as const"
                  :key="sideName"
                  :side="item.row[sideName]"
                  :type="item.row.type"
                  :query="search"
                  :threshold="threshold"
                  :preserve-paragraphs="preserveParagraphs"
                  :show-whitespace="showWhitespace"
                  :active-match-local-index="
                    activeFindMatch?.rowId === item.row.id && activeFindMatch?.side === sideName
                      ? activeFindMatch.localIndex
                      : -1
                  "
                  :moved-hint="
                    (sideName === 'left' && item.row.type === 'DELETE') ||
                    (sideName === 'right' && item.row.type === 'INSERT')
                      ? movedHints.get(item.row.id) || null
                      : null
                  "
                  @preview="openOriginal(item.row.id)"
                  @jump-moved="jumpToRowId"
                />
              </div>
            </template>
            <div
              v-if="virtualRange.bottomPad > 0"
              class="virtual-spacer"
              :style="{ height: `${virtualRange.bottomPad}px` }"
            />
          </div>

          <div v-else class="independent-columns workbench-independent">
            <div
              v-for="sideName in ['left', 'right'] as const"
              :key="sideName"
              :ref="
                (el) => {
                  if (sideName === 'left') leftPaneEl = el as HTMLElement | null
                  else rightPaneEl = el as HTMLElement | null
                }
              "
              class="independent-pane"
              :aria-label="sideName === 'left' ? '基准文件独立滚动' : '待审文件独立滚动'"
              tabindex="0"
              @scroll="sideName === 'left' ? onMainScroll($event) : undefined"
            >
              <div v-if="!displayItems.length" class="empty-inline">没有符合筛选条件的内容</div>
              <div
                v-if="virtualRange.topPad > 0"
                class="virtual-spacer"
                :style="{ height: `${virtualRange.topPad}px` }"
              />
              <template v-for="item in renderedItems" :key="item.key">
                <div v-if="item.kind === 'fold'" class="fold-bar compact-fold">
                  <button type="button" @click="expandFold(item, 'all')">
                    展开 {{ item.hiddenCount }} 段未变正文
                  </button>
                </div>
                <div
                  v-else
                  :id="`${sideName}-row-${item.row.id}`"
                  :data-row-id="item.row.id"
                  :data-item-key="item.key"
                  class="independent-row"
                  :class="[
                    item.row.type.toLowerCase(),
                    {
                      selected:
                        selectedRowId === item.row.id || changes[current]?.id === item.row.id,
                    },
                  ]"
                  @click="selectRow(item.row.id)"
                >
                  <DiffCell
                    :side="item.row[sideName]"
                    :type="item.row.type"
                    :query="search"
                    :threshold="threshold"
                    :preserve-paragraphs="preserveParagraphs"
                    :show-whitespace="showWhitespace"
                    :active-match-local-index="
                      activeFindMatch?.rowId === item.row.id && activeFindMatch?.side === sideName
                        ? activeFindMatch.localIndex
                        : -1
                    "
                    @preview="openOriginal(item.row.id)"
                    @jump-moved="jumpToRowId"
                  />
                </div>
              </template>
              <div
                v-if="virtualRange.bottomPad > 0"
                class="virtual-spacer"
                :style="{ height: `${virtualRange.bottomPad}px` }"
              />
            </div>
          </div>

          <DiffMinimap
            :items="displayItems"
            :selected-row-id="selectedRow?.id ?? null"
            :review-map="reviewMap"
            :viewport-top-ratio="viewportTopRatio"
            :viewport-height-ratio="viewportHeightRatio"
            @jump-ratio="jumpByMinimapRatio"
            @jump-row="jumpToRowId"
          />

          <div
            class="column-resizer"
            role="separator"
            tabindex="0"
            aria-label="调整双栏宽度"
            aria-orientation="vertical"
            :aria-valuenow="leftWidth"
            :aria-valuemin="30"
            :aria-valuemax="70"
            @pointerdown="resize"
            @pointermove="resize"
            @keydown="resizeKey"
            @dblclick="leftWidth = 50"
          />
        </div>
      </div>
    </div>

    <DiffInspector
      v-model:open="inspectorOpen"
      :row="selectedRow"
      :change-number="selectedChangeNumber"
      :total-changes="changes.length"
      :preserve-paragraphs="preserveParagraphs"
      :show-whitespace="showWhitespace"
      :review="selectedRow ? reviewMap[selectedRow.id] : undefined"
      :moved-hint="selectedRow ? movedHints.get(selectedRow.id) || null : null"
      @set-status="setRowReviewStatus"
      @set-note="setRowReviewNote"
      @open-original="openOriginal"
      @jump-row="jumpToRowId"
    />

    <SourceReview
      v-if="sourceReviewOpen"
      :task="task"
      :rows="result.rows"
      :initial-row-id="sourceReviewRow"
      @close="closeOriginal"
      @select="selectOriginal"
    />

    <el-dialog v-model="shortcutsOpen" title="快捷键速查" width="440px">
      <dl class="shortcut-list">
        <div>
          <dt><kbd>F7</kbd> / <kbd>Alt+↓</kbd> / <kbd>J</kbd></dt>
          <dd>下一处差异</dd>
        </div>
        <div>
          <dt><kbd>Shift+F7</kbd> / <kbd>Alt+↑</kbd> / <kbd>K</kbd></dt>
          <dd>上一处差异</dd>
        </div>
        <div>
          <dt><kbd>Ctrl+F</kbd></dt>
          <dd>页内查找文字（<kbd>Enter</kbd> / <kbd>Shift+Enter</kbd> 跳转命中）</dd>
        </div>
        <div>
          <dt><kbd>Space</kbd></dt>
          <dd>切换当前差异“已确认”状态</dd>
        </div>
        <div>
          <dt><kbd>Ctrl+D</kbd></dt>
          <dd>展开 / 收起左侧差异目录</dd>
        </div>
        <div>
          <dt><kbd>Ctrl+I</kbd></dt>
          <dd>展开 / 收起底部细节对齐栏</dd>
        </div>
        <div>
          <dt><kbd>Ctrl+O</kbd></dt>
          <dd>打开双栏原文核对视图</dd>
        </div>
        <div>
          <dt><kbd>Ctrl+B</kbd></dt>
          <dd>折叠 / 展开历史记录侧边栏</dd>
        </div>
        <div>
          <dt><kbd>?</kbd></dt>
          <dd>显示 / 隐藏本快捷键说明</dd>
        </div>
      </dl>
    </el-dialog>

    <el-drawer v-model="reviewOpen" title="OCR 需核对区域" size="440px">
      <p class="muted">包含未变化的低置信度区域，与差异筛选无关。高置信度文字仍需结合原件核对。</p>
      <button
        v-for="(item, index) in reviewRegions.slice((reviewPage - 1) * 100, reviewPage * 100)"
        :key="`${item.side}-${item.rowId}-${index}`"
        class="directory-entry"
        @click="selectReview(item.side, item.source)"
      >
        <strong
          >{{ item.side === 'left' ? '基准' : '待审' }} · {{ item.source.source?.location }} ·
          {{ ((item.source.source?.confidence || 0) * 100).toFixed(1) }}%</strong
        >
        <span>{{ item.source.text }}</span>
      </button>
      <el-pagination
        v-model:current-page="reviewPage"
        :page-size="100"
        :total="reviewRegions.length"
        layout="prev, pager, next"
      />
    </el-drawer>

    <el-drawer :model-value="!!preview" title="核对原文" size="65%" @close="preview = null">
      <template v-if="preview">
        <p>
          {{ preview.source?.source?.location || '原始文件' }}
          <span v-if="preview.source?.source?.confidence != null"
            >· OCR 置信度 {{ (preview.source.source.confidence * 100).toFixed(1) }}%</span
          >
        </p>
        <pre v-if="preview.source" class="source-text">{{
          preview.source.originalText ?? preview.source.text
        }}</pre>
        <div v-if="preview.source?.sourceRanges?.length" class="source-locations">
          <el-button
            v-for="(range, index) in previewLocations"
            :key="index"
            size="small"
            @click="preview = { ...preview, source: { ...preview.source!, source: range.source } }"
            >{{ range.source.location }}</el-button
          >
        </div>
        <a :href="previewUrl" target="_blank" rel="noopener">打开／下载原始文件</a>
        <div v-if="['png', 'jpg', 'jpeg'].includes(previewFormat)" class="image-preview">
          <img :src="previewUrl" alt="上传的合同原图" />
          <svg
            v-if="preview.source?.source?.polygon"
            viewBox="0 0 1 1"
            preserveAspectRatio="none"
            aria-label="当前文字识别区域"
          >
            <polygon :points="preview.source.source.polygon.map((p) => p.join(',')).join(' ')" />
          </svg>
        </div>
        <PdfPreview
          v-else-if="previewFormat === 'pdf'"
          :url="previewUrl"
          :page="preview.source?.source?.page || 1"
          :polygon="preview.source?.source?.polygon"
        />
        <p v-else class="muted">Word 和文本文件可下载后核对；上方保留当前块的原始提取文字。</p>
      </template>
    </el-drawer>
  </section>
</template>
