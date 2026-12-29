<script setup lang="ts">
import { computed, ref } from 'vue'
import type { DisplayItem } from '../diff'
import type { TaskReviewMap } from '../reviewStore'

const props = defineProps<{
  items: DisplayItem[]
  selectedRowId: number | null
  reviewMap: TaskReviewMap
  viewportTopRatio: number
  viewportHeightRatio: number
}>()

const emit = defineEmits<{
  jumpRatio: [ratio: number]
  jumpRow: [rowId: number]
}>()

const track = ref<HTMLElement | null>(null)
const dragging = ref(false)

const markers = computed(() => {
  const total = props.items.length
  if (!total) return []
  const list: {
    key: string
    rowId: number
    top: number
    height: number
    type: string
    status: string
    selected: boolean
  }[] = []
  for (let i = 0; i < total; i++) {
    const item = props.items[i]!
    if (item.kind !== 'row' || item.row.type === 'EQUAL') continue
    const status = props.reviewMap[item.row.id]?.status ?? 'pending'
    list.push({
      key: item.key,
      rowId: item.row.id,
      top: (i / total) * 100,
      height: Math.max(0.7, (1 / total) * 100),
      type: item.row.type.toLowerCase(),
      status,
      selected: props.selectedRowId === item.row.id,
    })
  }
  return list
})

function ratioFromEvent(event: PointerEvent) {
  const rect = track.value?.getBoundingClientRect()
  if (!rect || rect.height <= 0) return 0
  return Math.max(0, Math.min(1, (event.clientY - rect.top) / rect.height))
}

function onPointerDown(event: PointerEvent) {
  const el = event.currentTarget as HTMLElement
  el.setPointerCapture(event.pointerId)
  dragging.value = true
  emit('jumpRatio', ratioFromEvent(event))
}

function onPointerMove(event: PointerEvent) {
  if (!dragging.value) return
  emit('jumpRatio', ratioFromEvent(event))
}

function onPointerUp(event: PointerEvent) {
  if (!dragging.value) return
  dragging.value = false
  const el = event.currentTarget as HTMLElement
  if (el.hasPointerCapture(event.pointerId)) el.releasePointerCapture(event.pointerId)
}
</script>

<template>
  <div
    ref="track"
    class="diff-minimap"
    role="scrollbar"
    aria-label="全局差异概览条"
    :aria-valuenow="Math.round(viewportTopRatio * 100)"
    aria-valuemin="0"
    aria-valuemax="100"
    title="点击或拖动快速定位差异位置"
    @pointerdown="onPointerDown"
    @pointermove="onPointerMove"
    @pointerup="onPointerUp"
    @pointercancel="onPointerUp"
  >
    <div
      class="minimap-viewport"
      :style="{
        top: `${Math.max(0, Math.min(100 - Math.max(4, viewportHeightRatio * 100), viewportTopRatio * 100))}%`,
        height: `${Math.max(4, Math.min(100, viewportHeightRatio * 100))}%`,
      }"
    />
    <button
      v-for="m in markers"
      :key="m.key"
      type="button"
      class="minimap-tick"
      :class="[m.type, m.status, { selected: m.selected }]"
      :style="{ top: `${m.top}%`, height: `${m.height}%` }"
      tabindex="-1"
      @pointerdown.stop
      @click.stop="emit('jumpRow', m.rowId)"
    />
  </div>
</template>

<style scoped>
.diff-minimap {
  position: relative;
  width: 18px;
  flex-shrink: 0;
  background: #f3f6f8;
  border-left: 1px solid #dfe6eb;
  cursor: pointer;
  user-select: none;
  touch-action: none;
  overflow: hidden;
}
.minimap-viewport {
  position: absolute;
  left: 0;
  right: 0;
  background: rgba(8, 124, 120, 0.14);
  border-top: 1px solid rgba(8, 124, 120, 0.45);
  border-bottom: 1px solid rgba(8, 124, 120, 0.45);
  pointer-events: none;
  z-index: 2;
}
.minimap-tick {
  position: absolute;
  left: 3px;
  right: 3px;
  min-height: 3px;
  padding: 0;
  border: 0;
  border-radius: 1px;
  cursor: pointer;
  z-index: 1;
}
.minimap-tick.delete {
  background: #e05a47;
}
.minimap-tick.insert {
  background: #2ca069;
}
.minimap-tick.replace {
  background: #e29d23;
}
.minimap-tick.confirmed {
  opacity: 0.32;
}
.minimap-tick.flagged {
  background: #d946ef;
  left: 1px;
  right: 1px;
  min-height: 4px;
}
.minimap-tick.selected {
  left: 0;
  right: 0;
  min-height: 5px;
  box-shadow: 0 0 0 1px #087c78;
  z-index: 3;
}
</style>
