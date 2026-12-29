<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, ref, shallowRef, watch } from 'vue'
import {
  getDocument,
  GlobalWorkerOptions,
  Util,
  type PDFDocumentProxy,
  type PDFDocumentLoadingTask,
  type RenderTask,
} from 'pdfjs-dist'
import workerUrl from 'pdfjs-dist/build/pdf.worker.min.mjs?url'
import type { Side } from '../types'
import {
  canonicalText,
  fontAscentRatio,
  locateText,
  pageMarks,
  type NeighborContext,
  type PdfTextToken,
  type PageMark,
  type LocatedText,
} from '../preview'

const props = defineProps<{
  url: string
  target: Side | null
  converted?: boolean
  tone: 'left' | 'right'
  contextAnchors?: number[]
  neighbors?: NeighborContext
  locationRequest?: number
  externalZoom?: number
  externalScrollRatio?: number | null
}>()

const emit = defineEmits<{
  zoomChange: [zoom: number]
  scrollRatio: [ratio: number]
}>()

interface SelectableSpan {
  str: string
  x: number
  y: number
  width: number
  height: number
}

GlobalWorkerOptions.workerSrc = workerUrl
const canvas = ref<HTMLCanvasElement | null>(null)
const scroll = ref<HTMLElement | null>(null)
const sheet = ref<HTMLElement | null>(null)
const pageNumber = ref(1),
  total = ref(0),
  indexed = ref(0),
  zoom = ref(props.externalZoom ?? 1)
const loading = ref(true),
  rendering = ref(false),
  ready = ref(false),
  error = ref('')
const marks = shallowRef<PageMark[]>([])
const located = shallowRef<LocatedText | null>(null)
const fallback = ref(false)
const document = shallowRef<PDFDocumentProxy | null>(null)
const pageSpans = shallowRef<Record<number, SelectableSpan[]>>({})
let loadingTask: PDFDocumentLoadingTask | null = null
let renderTask: RenderTask | null = null
let generation = 0,
  renderGeneration = 0
let renderedPage = 0
let renderedDocument: PDFDocumentProxy | null = null
let text = ''
let tokens: PdfTextToken[] = []
let wheelCooldown = 0
let lastUserInteractionAt = 0
let skipNextFocusMark = false
let pendingSyncedFraction: number | null = null

const visibleMarks = computed(() => marks.value.filter((mark) => mark.page === pageNumber.value))
const visibleSpans = computed(() => pageSpans.value[pageNumber.value] || [])
const markedPages = computed(() => [...new Set(marks.value.map((mark) => mark.page))])
const candidatePages = computed(() =>
  (located.value?.candidates || []).map(
    (range) =>
      tokens.find((token) => token.start < range.start && range.start <= token.end)?.page ||
      tokens.find((token) => token.end > range.start)?.page ||
      1,
  ),
)
const locationLabel = computed(() => {
  if (!props.target) return '可滚轮连续翻页浏览原文，支持拖选复制'
  if (!ready.value) return `正在建立原文位置索引 ${indexed.value} / ${total.value || '—'}`
  if (fallback.value) return '按原文区域定位，请结合页面核对'
  if (located.value?.status === 'exact')
    return located.value.context ? '已定位对应删改位置（竖标处此侧无增删文字）' : '已定位变化文字'
  if (located.value?.status === 'partial') return '已定位部分文字，其余内容请结合上下文核对'
  if (located.value?.status === 'ambiguous') return '存在多处相同文字，请选择候选位置'
  return '未能可靠定位这段文字，可翻页核对或下载原件'
})

function markUserInteraction() {
  lastUserInteractionAt = Date.now()
}

function setZoom(nextZoom: number) {
  const clamped = Math.round(Math.max(0.7, Math.min(2, nextZoom)) * 10) / 10
  if (clamped !== zoom.value) {
    zoom.value = clamped
    emit('zoomChange', clamped)
  }
}

watch(
  () => props.externalZoom,
  (val) => {
    if (val != null && Math.abs(val - zoom.value) > 0.01) {
      zoom.value = val
    }
  },
)

watch(
  () => props.externalScrollRatio,
  (ratio) => {
    if (ratio == null || !scroll.value || !total.value) return
    const targetPage = Math.max(1, Math.min(total.value, Math.floor(ratio * total.value) + 1))
    const pageFrac = Math.max(0, Math.min(0.999, ratio * total.value - (targetPage - 1)))
    if (pageNumber.value !== targetPage) {
      skipNextFocusMark = true
      pendingSyncedFraction = pageFrac
      pageNumber.value = targetPage
    } else {
      const maxScroll = Math.max(0, scroll.value.scrollHeight - scroll.value.clientHeight)
      scroll.value.scrollTop = Math.max(0, Math.min(maxScroll, pageFrac * maxScroll))
    }
  },
)

function onPaneScroll() {
  // Only broadcast scroll ratio for genuine user scrolling, never for programmatic focusMark/sync.
  if (rendering.value || !scroll.value || !total.value) return
  if (Date.now() - lastUserInteractionAt > 400) return
  const maxScroll = Math.max(1, scroll.value.scrollHeight - scroll.value.clientHeight)
  const frac = Math.max(0, Math.min(0.999, scroll.value.scrollTop / maxScroll))
  emit('scrollRatio', (pageNumber.value - 1 + frac) / total.value)
}

function onWheel(event: WheelEvent) {
  markUserInteraction()
  if (event.ctrlKey || event.metaKey) {
    event.preventDefault()
    setZoom(zoom.value + (event.deltaY < 0 ? 0.2 : -0.2))
    return
  }
  const pane = scroll.value
  if (!pane || !total.value || rendering.value) return
  const now = Date.now()
  if (now < wheelCooldown) return
  const atBottom = pane.scrollTop + pane.clientHeight >= pane.scrollHeight - 4
  const atTop = pane.scrollTop <= 2
  if (event.deltaY > 18 && atBottom && pageNumber.value < total.value) {
    event.preventDefault()
    wheelCooldown = now + 260
    skipNextFocusMark = true
    pendingSyncedFraction = 0
    pageNumber.value++
  } else if (event.deltaY < -18 && atTop && pageNumber.value > 1) {
    event.preventDefault()
    wheelCooldown = now + 260
    skipNextFocusMark = true
    pendingSyncedFraction = 1
    pageNumber.value--
  }
}

function focusMark() {
  if (!scroll.value || !sheet.value) return
  const mark = visibleMarks.value[0]
  if (!mark) {
    scroll.value.scrollTop = 0
    return
  }
  const bounds = sheet.value.getBoundingClientRect(),
    pane = scroll.value.getBoundingClientRect()
  scroll.value.scrollTop +=
    bounds.top + (mark.box[1] + mark.box[3] / 2) * bounds.height - pane.top - pane.height / 2
  scroll.value.scrollLeft +=
    bounds.left + (mark.box[0] + mark.box[2] / 2) * bounds.width - pane.left - pane.width / 2
}

// Page, marks and scroll position form one update. New selections invalidate
// earlier work, including same-page selections made while another page draws.
async function updateView() {
  const current = ++renderGeneration
  const pdf = document.value
  const number = pageNumber.value
  const previous = renderTask
  previous?.cancel()
  if (!pdf || !canvas.value) return
  rendering.value = true
  try {
    // PDF.js must release the canvas before the next render can use it.
    await previous?.promise.catch(() => {})
    if (current !== renderGeneration || !canvas.value) return
    if (renderedDocument !== pdf || renderedPage !== number) {
      const page = await pdf.getPage(number)
      if (current !== renderGeneration || !canvas.value) {
        page.cleanup?.()
        return
      }
      try {
        const natural = page.getViewport({ scale: 1 })
        const viewport = page.getViewport({
          scale: Math.min(
            1.75,
            1400 / natural.width,
            Math.sqrt(2_400_000 / (natural.width * natural.height)),
          ),
        })
        renderedPage = 0
        canvas.value.width = Math.ceil(viewport.width)
        canvas.value.height = Math.ceil(viewport.height)
        const task = page.render({ canvas: canvas.value, viewport })
        renderTask = task
        await task.promise
        if (current !== renderGeneration) return
        renderTask = null
        renderedDocument = pdf
        renderedPage = number
      } finally {
        // Release decoded operator lists / font buffers immediately after painting to canvas.
        page.cleanup?.()
      }
    }
    await nextTick()
    // Wait for the page and location banner to acquire their final dimensions.
    await new Promise<void>((resolve) => requestAnimationFrame(() => resolve()))
    if (current !== renderGeneration) return
    if (skipNextFocusMark) {
      skipNextFocusMark = false
      const frac = pendingSyncedFraction
      pendingSyncedFraction = null
      if (scroll.value && frac != null) {
        const maxScroll = Math.max(0, scroll.value.scrollHeight - scroll.value.clientHeight)
        scroll.value.scrollTop = Math.max(0, Math.min(maxScroll, frac * maxScroll))
      }
    } else {
      focusMark()
    }
  } catch (reason) {
    if (
      current === renderGeneration &&
      !(reason instanceof Error && reason.name === 'RenderingCancelledException')
    )
      error.value = '页面绘制失败，请重新打开预览或下载原件'
  } finally {
    if (current === renderGeneration) rendering.value = false
  }
}

function sourceMarks(target: Side): PageMark[] {
  const changed = target.spans.filter((span) => span.kind !== 'EQUAL')
  const offsets = target.originalOffsets
  const selected = (target.sourceRanges || []).filter(
    (range) =>
      offsets &&
      changed.some((span) => {
        const from = offsets[span.start],
          to = offsets[span.end]
        return from !== undefined && to !== undefined && from < range.end && to > range.start
      }),
  )
  const sources = selected.length
    ? selected.map((range) => range.source)
    : target.source
      ? [target.source]
      : []
  return sources
    .filter((source) => source.polygon?.length && source.page > 0)
    .map((source) => {
      const xs = source.polygon!.map((point) => point[0]!),
        ys = source.polygon!.map((point) => point[1]!)
      return {
        page: source.page,
        kind: 'highlight' as const,
        box: [
          Math.min(...xs),
          Math.min(...ys),
          Math.max(...xs) - Math.min(...xs),
          Math.max(...ys) - Math.min(...ys),
        ],
      }
    })
}

function locate() {
  if (!ready.value) return
  skipNextFocusMark = false
  pendingSyncedFraction = null
  let nextFallback = false
  let nextLocated: LocatedText | null = null
  let nextMarks: PageMark[] = []
  if (props.target) {
    const preferred = props.converted
      ? []
      : tokens.filter((token) => token.page === props.target?.source?.page)
    nextLocated = locateText(text, props.target, preferred, props.contextAnchors, props.neighbors)
    nextMarks = pageMarks(tokens, nextLocated.ranges)
    if (!nextMarks.length && nextLocated.status !== 'ambiguous' && !props.converted) {
      nextMarks = sourceMarks(props.target)
      nextFallback = nextMarks.length > 0
    }
  }
  fallback.value = nextFallback
  located.value = nextLocated
  marks.value = nextMarks
  const next = nextMarks[0]?.page
  if (next) pageNumber.value = next
}

function chooseCandidate(index: number) {
  const range = located.value?.candidates[index]
  if (!range) return
  skipNextFocusMark = false
  marks.value = pageMarks(tokens, [range])
  const next = marks.value[0]?.page
  if (next) pageNumber.value = next
}
function showPage(number: number) {
  skipNextFocusMark = false
  pageNumber.value = number
}

function clamp01(n: number) {
  return Math.max(0, Math.min(1, n))
}

function pushMergedSpan(list: SelectableSpan[], str: string, x: number, y: number, w: number, h: number) {
  if (!str || !Number.isFinite(x) || !Number.isFinite(y) || !Number.isFinite(w) || !Number.isFinite(h)) return
  if (x > 1.05 || y > 1.05 || x + w < -0.05 || y + h < -0.05) return
  const cx = clamp01(x)
  const cy = clamp01(y)
  const cw = Math.max(0.002, Math.min(1 - cx, w))
  const ch = Math.max(0.002, Math.min(1 - cy, h))
  const last = list[list.length - 1]
  // Merge adjacent glyphs on the same visual line so LibreOffice per-character PDFs
  // render ~35 line spans instead of 1,500+ individual DOM nodes per page.
  if (
    last &&
    Math.abs(last.y - cy) <= Math.max(last.height, ch) * 0.45 &&
    cx >= last.x + last.width - ch * 0.3 &&
    cx <= last.x + last.width + ch * 1.4
  ) {
    last.str += str
    last.width = Math.min(1 - last.x, Math.max(last.width, cx + cw - last.x))
    last.height = Math.max(last.height, ch)
  } else if (list.length < 400) {
    list.push({ str, x: cx, y: cy, width: cw, height: ch })
  }
}

watch(
  () => props.url,
  async (url) => {
    const current = ++generation
    ++renderGeneration
    renderTask?.cancel()
    if (loadingTask) void loadingTask.destroy().catch(() => {})
    document.value = null
    renderedDocument = null
    renderedPage = 0
    loading.value = true
    ready.value = false
    error.value = ''
    indexed.value = 0
    total.value = 0
    text = ''
    tokens = []
    marks.value = []
    pageSpans.value = {}
    loadingTask = getDocument({
      url,
      withCredentials: true,
      enableXfa: false,
      cMapUrl: '/pdfjs/cmaps/',
      cMapPacked: true,
      standardFontDataUrl: '/pdfjs/standard_fonts/',
      wasmUrl: '/pdfjs/wasm/',
    })
    try {
      const pdf = await loadingTask.promise
      if (current !== generation) return
      if (pdf.numPages > 200) throw new Error('预览最多支持 200 页，请下载原件核对')
      document.value = pdf
      total.value = pdf.numPages
      pageNumber.value =
        !props.converted && props.target?.source?.page
          ? Math.min(pdf.numPages, props.target.source.page)
          : 1
      loading.value = false
      const spansMap: Record<number, SelectableSpan[]> = {}
      for (let number = 1; number <= pdf.numPages; number++) {
        if (current !== generation) return
        const page = await pdf.getPage(number)
        const viewport = page.getViewport({ scale: 1 })
        const content = await page.getTextContent()
        page.cleanup?.()
        if (current !== generation) return
        const currentSpans: SelectableSpan[] = []
        for (const item of content.items) {
          if (!('str' in item)) continue
          const matrix = Util.transform(viewport.transform, item.transform)
          const height = Math.hypot(matrix[2]!, matrix[3]!)
          const angle = Math.atan2(matrix[1]!, matrix[0]!)
          const style = content.styles[item.fontName]
          const ascent = fontAscentRatio(style?.ascent, style?.descent)
          const width = item.width * viewport.scale
          const x = matrix[4]!,
            y = matrix[5]!
          const points = [
            [x + Math.sin(angle) * height * ascent, y - Math.cos(angle) * height * ascent],
            [
              x + Math.cos(angle) * width + Math.sin(angle) * height * ascent,
              y + Math.sin(angle) * width - Math.cos(angle) * height * ascent,
            ],
            [
              x - Math.sin(angle) * height * (1 - ascent),
              y + Math.cos(angle) * height * (1 - ascent),
            ],
            [
              x + Math.cos(angle) * width - Math.sin(angle) * height * (1 - ascent),
              y + Math.sin(angle) * width + Math.cos(angle) * height * (1 - ascent),
            ],
          ]
          const xs = points.map((point) => point[0]!),
            ys = points.map((point) => point[1]!)
          const bx = Math.min(...xs) / viewport.width
          const by = Math.min(...ys) / viewport.height
          const bw = Math.max(1, Math.max(...xs) - Math.min(...xs)) / viewport.width
          const bh = Math.max(1, Math.max(...ys) - Math.min(...ys)) / viewport.height
          if (item.str) {
            pushMergedSpan(currentSpans, item.str, bx, by, bw, bh)
          }
          const normalized = canonicalText(item.str).text
          if (!normalized) continue
          tokens.push({
            start: text.length,
            end: text.length + normalized.length,
            page: number,
            box: [clamp01(bx), clamp01(by), Math.max(0.001, Math.min(1, bw)), Math.max(0.001, Math.min(1, bh))],
          })
          text += normalized
          if (text.length > 1_200_000) throw new Error('原文文字量超过定位上限，请下载原件核对')
        }
        spansMap[number] = currentSpans
        indexed.value = number
        if (number % 4 === 0) await new Promise((resolve) => setTimeout(resolve, 0))
      }
      pageSpans.value = spansMap
      ready.value = true
      locate()
    } catch (reason) {
      if (current === generation)
        error.value = reason instanceof Error ? reason.message : '无法读取原文预览'
    } finally {
      if (current === generation) loading.value = false
    }
  },
  { immediate: true },
)
watch(
  [() => props.target, () => props.locationRequest, () => props.contextAnchors, () => props.neighbors],
  locate,
  { flush: 'post' },
)
watch([document, pageNumber, zoom, marks], () => void updateView(), { flush: 'post' })
onBeforeUnmount(() => {
  ++generation
  ++renderGeneration
  renderTask?.cancel()
  renderTask = null
  if (canvas.value) {
    canvas.value.width = 0
    canvas.value.height = 0
  }
  if (loadingTask) void loadingTask.destroy().catch(() => {})
  loadingTask = null
  document.value = null
  tokens = []
  text = ''
  pageSpans.value = {}
})
</script>

<template>
  <div class="source-pdf">
    <div class="original-controls">
      <el-button
        size="small"
        :disabled="pageNumber <= 1 || !total"
        aria-label="原文上一页"
        @click="pageNumber--"
        >‹</el-button
      >
      <label
        >第
        <input
          aria-label="原文页码"
          type="number"
          :value="pageNumber"
          min="1"
          :max="total || 1"
          @change="
            pageNumber = Math.max(
              1,
              Math.min(total, Number(($event.target as HTMLInputElement).value) || 1),
            )
          "
        />
        / {{ total || '—' }} 页</label
      >
      <el-button
        size="small"
        :disabled="pageNumber >= total"
        aria-label="原文下一页"
        @click="pageNumber++"
        >›</el-button
      >
      <el-button
        size="small"
        :disabled="zoom <= 0.7"
        aria-label="缩小原文"
        @click="setZoom(zoom - 0.2)"
        >−</el-button
      >
      <button class="zoom-reset" title="点击重置为适应宽度 100%" @click="setZoom(1)">
        {{ Math.round(zoom * 100) }}%
      </button>
      <el-button
        size="small"
        :disabled="zoom >= 2"
        aria-label="放大原文"
        @click="setZoom(zoom + 0.2)"
        >＋</el-button
      >
      <el-button size="small" :disabled="!marks.length" @click="locate">回到差异</el-button>
    </div>
    <div
      class="original-location"
      :class="{ uncertain: ready && located && located.status !== 'exact' }"
      role="status"
    >
      {{ locationLabel }}
      <span v-if="markedPages.length > 1" class="location-pages">
        <button
          v-for="number in markedPages"
          :key="number"
          :class="{ active: number === pageNumber }"
          @click="showPage(number)"
        >
          第 {{ number }} 页
        </button>
      </span>
      <span v-if="located?.status === 'ambiguous'" class="location-pages">
        <button
          v-for="(number, index) in candidatePages"
          :key="index"
          @click="chooseCandidate(index)"
        >
          候选 {{ index + 1 }} · 第 {{ number }} 页
        </button>
      </span>
    </div>
    <p v-if="loading" class="preview-loading" role="status">正在载入原文页面…</p>
    <p v-if="error" class="preview-error" role="alert">{{ error }}</p>
    <div
      ref="scroll"
      class="original-page-scroll"
      :aria-busy="rendering"
      @pointerdown="markUserInteraction"
      @touchstart.passive="markUserInteraction"
      @wheel="onWheel"
      @scroll="onPaneScroll"
    >
      <div ref="sheet" class="original-pdf-sheet" :style="{ width: `${zoom * 100}%` }">
        <canvas ref="canvas" role="img" aria-label="原文页面" />
        <div
          v-if="!rendering && visibleSpans.length"
          class="pdf-text-layer"
          aria-hidden="true"
        >
          <span
            v-for="(sp, idx) in visibleSpans"
            :key="idx"
            class="pdf-text-span"
            :style="{
              left: `${sp.x * 100}%`,
              top: `${sp.y * 100}%`,
              width: `${sp.width * 100}%`,
              height: `${sp.height * 100}%`,
            }"
            >{{ sp.str }}</span
          >
        </div>
        <svg
          v-if="!rendering && visibleMarks.length"
          class="original-marks"
          :class="[
            tone,
            { context: located?.context || fallback || located?.status === 'ambiguous' },
          ]"
          viewBox="0 0 1 1"
          preserveAspectRatio="none"
          aria-label="差异文字位置"
        >
          <template v-for="(mark, index) in visibleMarks" :key="index">
            <template v-if="mark.kind === 'caret'">
              <rect
                class="gap-caret-bar"
                :x="mark.box[0]"
                :y="Math.max(0, mark.box[1] - 0.002)"
                :width="mark.box[2]"
                :height="Math.min(1, mark.box[3] + 0.004)"
              />
              <polygon
                class="gap-caret-pin"
                :points="`${Math.max(0, mark.box[0] + mark.box[2] / 2 - 0.007)},${Math.max(0, mark.box[1] - 0.008)} ${Math.min(1, mark.box[0] + mark.box[2] / 2 + 0.007)},${Math.max(0, mark.box[1] - 0.008)} ${mark.box[0] + mark.box[2] / 2},${Math.max(0, mark.box[1] - 0.001)}`"
              />
            </template>
            <rect
              v-else
              :x="mark.box[0]"
              :y="mark.box[1]"
              :width="mark.box[2]"
              :height="mark.box[3]"
            />
          </template>
        </svg>
      </div>
    </div>
  </div>
</template>
