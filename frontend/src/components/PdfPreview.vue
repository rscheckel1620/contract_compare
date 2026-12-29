<script setup lang="ts">
import { nextTick, onBeforeUnmount, ref, watch } from 'vue'
import {
  getDocument,
  GlobalWorkerOptions,
  type PDFDocumentProxy,
  type PDFDocumentLoadingTask,
  type RenderTask,
} from 'pdfjs-dist'
import workerUrl from 'pdfjs-dist/build/pdf.worker.min.mjs?url'

const props = defineProps<{ url: string; page: number; polygon?: number[][] | null }>()
GlobalWorkerOptions.workerSrc = workerUrl
const canvas = ref<HTMLCanvasElement | null>(null)
const region = ref<SVGPolygonElement | null>(null)
const pageNumber = ref(props.page || 1)
const totalPages = ref(0)
const busy = ref(true)
const error = ref('')
let document: PDFDocumentProxy | null = null
let loadingTask: PDFDocumentLoadingTask | null = null
let renderTask: RenderTask | null = null
let generation = 0
let renderGeneration = 0

async function renderPage() {
  const pdf = document
  if (!pdf) return
  const current = ++renderGeneration
  renderTask?.cancel()
  busy.value = true
  error.value = ''
  try {
    if (pageNumber.value < 1 || pageNumber.value > pdf.numPages)
      throw new Error('Page outside document')
    const page = await pdf.getPage(pageNumber.value)
    await nextTick()
    if (current !== renderGeneration || !canvas.value) return
    const natural = page.getViewport({ scale: 1 })
    const scale = Math.min(
      2,
      1400 / natural.width,
      Math.sqrt(4_000_000 / (natural.width * natural.height)),
    )
    const viewport = page.getViewport({ scale })
    canvas.value.width = Math.ceil(viewport.width)
    canvas.value.height = Math.ceil(viewport.height)
    renderTask = page.render({ canvas: canvas.value, viewport })
    await renderTask.promise
  } catch (reason) {
    if (
      current === renderGeneration &&
      !(reason instanceof Error && reason.name === 'RenderingCancelledException')
    )
      error.value = '当前浏览器无法绘制该 PDF 页面，请打开原始文件核对。'
  } finally {
    if (current === renderGeneration) busy.value = false
  }
}

watch(
  () => props.url,
  async (url) => {
    const current = ++generation
    ++renderGeneration
    renderTask?.cancel()
    if (loadingTask) void loadingTask.destroy().catch(() => {})
    document = null
    totalPages.value = 0
    busy.value = true
    error.value = ''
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
      document = pdf
      totalPages.value = pdf.numPages
      pageNumber.value = props.page || 1
      await renderPage()
    } catch {
      if (current === generation) {
        error.value =
          '无法读取 PDF 原文，文件可能已到期或当前浏览器不支持预览，请重新打开任务或下载原件。'
        busy.value = false
      }
    }
  },
  { immediate: true },
)
watch(
  () => props.page,
  (page) => {
    pageNumber.value = page || 1
  },
)
watch(pageNumber, () => void renderPage())
function focusRegion() {
  const target = region.value
  const pane = canvas.value?.closest<HTMLElement>('.el-drawer__body')
  if (!target || !pane || busy.value || error.value) return
  const box = target.getBoundingClientRect()
  const bounds = pane.getBoundingClientRect()
  pane.scrollTop += box.top + box.height / 2 - bounds.top - pane.clientHeight / 2
}
watch([busy, () => props.polygon], () => void nextTick(focusRegion), { flush: 'post' })
onBeforeUnmount(() => {
  ++generation
  ++renderGeneration
  renderTask?.cancel()
  if (loadingTask) void loadingTask.destroy().catch(() => {})
})
</script>

<template>
  <section class="pdf-original">
    <div class="pdf-navigation">
      <el-button :disabled="busy || pageNumber <= 1" @click="pageNumber--">上一页</el-button>
      <span>第 {{ pageNumber }} / {{ totalPages || '—' }} 页</span>
      <el-button :disabled="busy || pageNumber >= totalPages" @click="pageNumber++"
        >下一页</el-button
      >
      <el-button v-if="polygon && pageNumber === page" :disabled="busy" @click="focusRegion"
        >定位标记区域</el-button
      >
      <span v-if="busy" role="status">正在加载原文…</span>
    </div>
    <el-alert v-if="error" :title="error" type="warning" :closable="false" />
    <p v-else-if="!polygon" class="muted">该文字定位到页，请结合页面内容核对。</p>
    <div v-show="!error" class="pdf-page">
      <canvas ref="canvas" role="img" aria-label="PDF 原文页面" />
      <svg
        v-if="!busy && polygon && pageNumber === page"
        viewBox="0 0 1 1"
        preserveAspectRatio="none"
        aria-label="当前 PDF 文字识别区域"
      >
        <polygon ref="region" :points="polygon.map((point) => point.join(',')).join(' ')" />
      </svg>
    </div>
  </section>
</template>
