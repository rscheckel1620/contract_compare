<script setup lang="ts">
import { computed, defineAsyncComponent, nextTick, onBeforeUnmount, ref, watch } from 'vue'
import type { Side } from '../types'
import { canonicalText, locateText, type NeighborContext, type TextRange } from '../preview'

const SourcePdf = defineAsyncComponent(() => import('./SourcePdf.vue'))
const props = defineProps<{
  fileId: string
  filename: string
  format: string
  target: Side | null
  tone: 'left' | 'right'
  encoding?: string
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

const converted = computed(() => ['doc', 'docx'].includes(props.format))
const url = ref(''),
  busy = ref(false),
  error = ref(''),
  text = ref('')
const textPane = ref<HTMLElement | null>(null)
const imagePane = ref<HTMLElement | null>(null)
const originalUrl = computed(() => `/api/v1/files/${props.fileId}/content`)
let controller: AbortController | null = null
let objectUrl = '',
  generation = 0
const normalized = computed(() => canonicalText(text.value))
const textLocation = computed(() =>
  props.target
    ? locateText(normalized.value.text, props.target, [], props.contextAnchors, props.neighbors)
    : null,
)
const chosenCandidate = ref<TextRange | null>(null)
const textSegments = computed(() => {
  const ranges = chosenCandidate.value ? [chosenCandidate.value] : textLocation.value?.ranges || []
  const merged: TextRange[] = []
  for (const range of [...ranges].sort((a, b) => a.start - b.start || a.end - b.end)) {
    const last = merged[merged.length - 1]
    if (
      last &&
      (range.start < last.end ||
        (range.start === last.start && range.end === last.end) ||
        (range.start === last.end && last.start < last.end && range.start < range.end))
    ) {
      last.end = Math.max(last.end, range.end)
    } else {
      merged.push({ ...range })
    }
  }
  const chunks: { text: string; kind: 'plain' | 'mark' | 'caret' }[] = []
  let cursor = 0
  for (const range of merged) {
    const from = normalized.value.offsets[range.start]!,
      to = normalized.value.offsets[range.end]!
    if (from > cursor) chunks.push({ text: text.value.slice(cursor, from), kind: 'plain' })
    if (range.start === range.end) {
      chunks.push({ text: '', kind: 'caret' })
    } else {
      chunks.push({ text: text.value.slice(from, to), kind: 'mark' })
    }
    cursor = to
  }
  if (cursor < text.value.length) chunks.push({ text: text.value.slice(cursor), kind: 'plain' })
  return chunks
})
const imagePolygon = computed(() =>
  props.target?.source?.polygon?.map((point) => point.join(',')).join(' '),
)
async function focusText() {
  await nextTick()
  const mark = textPane.value?.querySelector('mark, .original-gap-caret')
  if (mark && textPane.value)
    textPane.value.scrollTop +=
      mark.getBoundingClientRect().top -
      textPane.value.getBoundingClientRect().top -
      textPane.value.clientHeight / 3
}
function selectTextCandidate(candidate: TextRange) {
  chosenCandidate.value = candidate
  void focusText()
}
async function focusImage() {
  await nextTick()
  const pane = imagePane.value
  const image = pane?.querySelector('img')
  const polygon = props.target?.source?.polygon
  if (!pane || !image || !polygon?.length) return
  const ys = polygon.map((point) => point[1]!)
  const box = image.getBoundingClientRect()
  pane.scrollTop +=
    box.top +
    ((Math.min(...ys) + Math.max(...ys)) / 2) * box.height -
    pane.getBoundingClientRect().top -
    pane.clientHeight / 2
}
async function load() {
  const current = ++generation
  controller?.abort()
  controller = new AbortController()
  if (objectUrl) URL.revokeObjectURL(objectUrl)
  objectUrl = ''
  url.value = ''
  text.value = ''
  error.value = ''
  if (!converted.value && props.format !== 'txt') {
    url.value = originalUrl.value
    return
  }
  busy.value = true
  try {
    let response: Response | undefined
    for (let attempt = 0; attempt < 8; attempt++) {
      response = await fetch(
        converted.value ? `/api/v1/files/${props.fileId}/preview` : originalUrl.value,
        { credentials: 'same-origin', cache: 'no-store', signal: controller.signal },
      )
      if (![502, 503, 504].includes(response.status) || attempt === 7) break
      await response.arrayBuffer()
      await new Promise((resolve) => setTimeout(resolve, Math.min(6000, 1500 * (attempt + 1))))
      if (current !== generation) return
    }
    if (!response?.ok) {
      if (response?.status === 401) window.dispatchEvent(new Event('session-expired'))
      const body = await response?.json().catch(() => ({}))
      throw new Error(body?.message || '原文预览暂不可用，请重试')
    }
    const bytes = await response.arrayBuffer()
    if (current !== generation) return
    if (converted.value) {
      objectUrl = URL.createObjectURL(new Blob([bytes], { type: 'application/pdf' }))
      url.value = objectUrl
    } else {
      let encoding = props.encoding || 'UTF-8'
      if (encoding === 'UTF-16')
        encoding = new Uint8Array(bytes)[0] === 0xfe ? 'UTF-16BE' : 'UTF-16LE'
      text.value = new TextDecoder(encoding, { fatal: true }).decode(bytes)
      await focusText()
    }
  } catch (reason) {
    if (current === generation && !(reason instanceof Error && reason.name === 'AbortError'))
      error.value = reason instanceof Error ? reason.message : '无法载入原文'
  } finally {
    if (current === generation) busy.value = false
  }
}
watch(
  () => props.fileId,
  () => void load(),
  { immediate: true },
)
watch([() => props.target, () => props.locationRequest], () => {
  chosenCandidate.value = null
  void focusText()
  void focusImage()
})
onBeforeUnmount(() => {
  ++generation
  controller?.abort()
  if (objectUrl) URL.revokeObjectURL(objectUrl)
})
</script>

<template>
  <section
    class="original-pane"
    :class="tone"
    :aria-label="tone === 'left' ? '基准原文预览' : '待审原文预览'"
  >
    <header class="original-pane-heading">
      <span class="file-letter" :class="{ right: tone === 'right' }">{{
        tone === 'left' ? 'A' : 'B'
      }}</span>
      <strong :title="filename">{{ filename }}</strong>
      <a :href="originalUrl" target="_blank" rel="noopener">下载原件</a>
    </header>
    <p v-if="converted" class="original-format-note">
      Word 排版预览 · 分页或字体可能与本机 Word 略有不同
    </p>
    <p v-if="busy" class="preview-loading" role="status">正在准备原文预览，首次打开需要几秒…</p>
    <div v-if="error" class="preview-error" role="alert">
      {{ error }} <el-button size="small" @click="load">重新加载</el-button>
    </div>
    <SourcePdf
      v-if="url && ['pdf', 'doc', 'docx'].includes(format)"
      :url="url"
      :target="target"
      :converted="converted"
      :tone="tone"
      :context-anchors="contextAnchors"
      :neighbors="neighbors"
      :location-request="locationRequest"
      :external-zoom="externalZoom"
      :external-scroll-ratio="externalScrollRatio"
      @zoom-change="(z) => emit('zoomChange', z)"
      @scroll-ratio="(r) => emit('scrollRatio', r)"
    />
    <template v-else-if="format === 'txt' && !busy && !error">
      <div class="original-location" role="status">
        {{
          !target
            ? '原始文本'
            : textLocation?.status === 'exact'
              ? textLocation.context
                ? '已定位对应删改位置（竖标处此侧无增删文字）'
                : '已定位对应文字'
              : textLocation?.status === 'ambiguous'
                ? '有多处相同文字，请选择位置'
                : '未能完整定位，可在原文中核对'
        }}
        <button
          v-for="(candidate, index) in textLocation?.candidates || []"
          :key="index"
          @click="selectTextCandidate(candidate)"
        >
          候选 {{ index + 1 }}
        </button>
        <el-button v-if="textLocation?.ranges.length" text size="small" @click="focusText"
          >回到差异</el-button
        >
      </div>
      <pre
        ref="textPane"
        class="original-text-scroll"
      ><template v-for="(chunk, index) in textSegments" :key="index"><mark v-if="chunk.kind === 'mark'" :class="tone">{{ chunk.text }}</mark><span v-else-if="chunk.kind === 'caret'" class="original-gap-caret" :class="tone" title="对应另一侧的删改位置" aria-label="对应删改位置" /><template v-else>{{ chunk.text }}</template></template></pre>
    </template>
    <div
      v-else-if="url && ['png', 'jpg', 'jpeg'].includes(format)"
      ref="imagePane"
      class="original-image-scroll"
    >
      <p class="original-location">
        {{ target ? '标记为识别文字所在区域，请核对图片内容' : '原始图片' }}
      </p>
      <div class="image-preview">
        <img :src="url" alt="上传的合同原图" @load="focusImage" />
        <svg
          v-if="imagePolygon"
          viewBox="0 0 1 1"
          preserveAspectRatio="none"
          aria-label="差异所在识别区域"
        >
          <polygon :points="imagePolygon" />
        </svg>
      </div>
    </div>
  </section>
</template>
