<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue'
import { Check, Flag, Close } from '@element-plus/icons-vue'
import type { Row } from '../types'
import { typeLabels } from '../diff'
import type { ReviewStatus, TaskReviewMap } from '../reviewStore'

const props = defineProps<{
  changes: Row[]
  selectedRowId: number | null
  reviewMap: TaskReviewMap
  reviewFilter: 'ALL' | 'PENDING' | 'CONFIRMED' | 'FLAGGED'
  reviewStats: { total: number; confirmed: number; flagged: number; pending: number }
}>()

const emit = defineEmits<{
  select: [index: number]
  close: []
  'update:reviewFilter': [value: 'ALL' | 'PENDING' | 'CONFIRMED' | 'FLAGGED']
  cycleStatus: [rowId: number]
}>()

const listEl = ref<HTMLElement | null>(null)
const page = ref(1)
const pageSize = 200

const visibleChanges = computed(() =>
  props.changes.slice((page.value - 1) * pageSize, page.value * pageSize),
)

watch(
  () => props.selectedRowId,
  async (id) => {
    if (id == null) return
    const idx = props.changes.findIndex((r) => r.id === id)
    if (idx >= 0) {
      const targetPage = Math.floor(idx / pageSize) + 1
      if (page.value !== targetPage) page.value = targetPage
      await nextTick()
      const el = listEl.value?.querySelector<HTMLElement>(`[data-outline-id="${id}"]`)
      el?.scrollIntoView({ block: 'nearest' })
    }
  },
)

function snippet(row: Row, side: 'left' | 'right') {
  const s = row[side]
  if (!s) return ''
  const changed = s.spans
    .filter((sp) => sp.kind !== 'EQUAL')
    .map((sp) => sp.text)
    .join(' … ')
  return (changed || s.text).slice(0, 72)
}

function statusOf(rowId: number): ReviewStatus {
  return props.reviewMap[rowId]?.status ?? 'pending'
}

const progressPercent = computed(() =>
  props.reviewStats.total
    ? Math.round((props.reviewStats.confirmed / props.reviewStats.total) * 100)
    : 0,
)
</script>

<template>
  <aside class="diff-outline" aria-label="差异目录">
    <div class="outline-head">
      <div class="outline-title">
        <strong>差异目录</strong>
        <span class="outline-count">{{ changes.length }}</span>
      </div>
      <el-button text size="small" :icon="Close" aria-label="收起差异目录" @click="emit('close')" />
    </div>
    <div v-if="reviewStats.total > 0" class="outline-progress">
      <div class="outline-progress-meta">
        <span>审阅进度 {{ reviewStats.confirmed }} / {{ reviewStats.total }}</span>
        <span v-if="reviewStats.flagged" class="outline-flagged">存疑 {{ reviewStats.flagged }}</span>
      </div>
      <div class="outline-progress-bar">
        <div class="outline-progress-fill" :style="{ width: `${progressPercent}%` }" />
      </div>
      <div class="outline-filters" role="group" aria-label="按审阅状态筛选">
        <button
          v-for="opt in [
            { id: 'ALL', label: '全部' },
            { id: 'PENDING', label: '待核对' },
            { id: 'CONFIRMED', label: '已确认' },
            { id: 'FLAGGED', label: '存疑' },
          ] as const"
          :key="opt.id"
          type="button"
          class="outline-filter-btn"
          :class="{ active: reviewFilter === opt.id }"
          @click="emit('update:reviewFilter', opt.id)"
        >
          {{ opt.label }}
        </button>
      </div>
    </div>
    <div ref="listEl" class="outline-list">
      <div v-if="!visibleChanges.length" class="outline-empty">当前筛选下没有差异项</div>
      <div
        v-for="(row, i) in visibleChanges"
        :key="row.id"
        :data-outline-id="row.id"
        class="directory-entry outline-item"
        :class="[
          row.type.toLowerCase(),
          statusOf(row.id),
          { active: selectedRowId === row.id },
        ]"
        role="button"
        tabindex="0"
        @click="emit('select', (page - 1) * pageSize + i)"
        @keydown.enter="emit('select', (page - 1) * pageSize + i)"
      >
        <div class="outline-item-top">
          <span class="outline-idx">#{{ (page - 1) * pageSize + i + 1 }}</span>
          <span class="outline-type" :class="row.type.toLowerCase()">{{ typeLabels[row.type] }}</span>
          <span v-if="row.left?.source?.page || row.right?.source?.page" class="outline-page">
            P{{ row.left?.source?.page || row.right?.source?.page }}
          </span>
          <button
            type="button"
            class="outline-status-btn"
            :class="statusOf(row.id)"
            :title="
              statusOf(row.id) === 'confirmed'
                ? '已确认（点击切换状态）'
                : statusOf(row.id) === 'flagged'
                  ? '存疑（点击切换状态）'
                  : '标记为已确认'
            "
            @click.stop="emit('cycleStatus', row.id)"
          >
            <el-icon v-if="statusOf(row.id) === 'flagged'"><Flag /></el-icon>
            <el-icon v-else><Check /></el-icon>
          </button>
        </div>
        <div v-if="snippet(row, 'left')" class="outline-snippet left">
          <small>原</small>{{ snippet(row, 'left') }}
        </div>
        <div v-if="snippet(row, 'right')" class="outline-snippet right">
          <small>新</small>{{ snippet(row, 'right') }}
        </div>
        <div v-if="reviewMap[row.id]?.note" class="outline-note">
          备注：{{ reviewMap[row.id]!.note }}
        </div>
      </div>
    </div>
    <div v-if="changes.length > pageSize" class="outline-pager">
      <el-pagination
        v-model:current-page="page"
        :page-size="pageSize"
        :total="changes.length"
        layout="prev, pager, next"
        small
        :pager-count="5"
      />
    </div>
  </aside>
</template>

<style scoped>
.diff-outline {
  width: 264px;
  min-width: 220px;
  flex-shrink: 0;
  display: flex;
  flex-direction: column;
  background: #fff;
  border-right: 1px solid #dfe6eb;
  min-height: 0;
}
.outline-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 8px 10px 8px 12px;
  border-bottom: 1px solid #edf1f4;
  background: #f8fafb;
}
.outline-title {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 12px;
  color: #243b47;
}
.outline-count {
  background: #e7f0ef;
  color: #087c78;
  font-size: 11px;
  padding: 1px 6px;
  border-radius: 10px;
  font-variant-numeric: tabular-nums;
}
.outline-progress {
  padding: 8px 12px;
  border-bottom: 1px solid #edf1f4;
  background: #fbfcfd;
}
.outline-progress-meta {
  display: flex;
  justify-content: space-between;
  font-size: 11px;
  color: #657987;
  margin-bottom: 5px;
}
.outline-flagged {
  color: #b45309;
  font-weight: 600;
}
.outline-progress-bar {
  height: 4px;
  background: #e6edf1;
  border-radius: 2px;
  overflow: hidden;
  margin-bottom: 7px;
}
.outline-progress-fill {
  height: 100%;
  background: #087c78;
  transition: width 0.2s ease;
}
.outline-filters {
  display: flex;
  gap: 4px;
}
.outline-filter-btn {
  flex: 1;
  border: 1px solid #e1e8ed;
  background: #fff;
  color: #60727f;
  font-size: 11px;
  padding: 2px 4px;
  border-radius: 4px;
}
.outline-filter-btn.active {
  background: #eaf5f3;
  border-color: #8cc4be;
  color: #087c78;
  font-weight: 600;
}
.outline-list {
  flex: 1;
  overflow: auto;
  padding: 8px;
}
.outline-empty {
  padding: 24px 8px;
  text-align: center;
  font-size: 12px;
  color: #8b9aa5;
}
.outline-item {
  padding: 8px 9px;
  margin-bottom: 6px;
  border: 1px solid #e4eaef;
  border-radius: 6px;
  background: #fff;
  cursor: pointer;
  transition:
    border-color 0.12s,
    background 0.12s;
}
.outline-item:hover {
  background: #f5faf9;
  border-color: #b7d7d2;
}
.outline-item.active {
  background: #eef8f6;
  border-color: #087c78;
  box-shadow: inset 3px 0 #087c78;
}
.outline-item.confirmed {
  opacity: 0.72;
}
.outline-item.flagged {
  border-color: #f3c295;
  background: #fffaf3;
}
.outline-item-top {
  display: flex;
  align-items: center;
  gap: 5px;
  margin-bottom: 4px;
}
.outline-idx {
  font-size: 11px;
  font-weight: 600;
  color: #415968;
  font-variant-numeric: tabular-nums;
}
.outline-type {
  font-size: 10px;
  padding: 1px 5px;
  border-radius: 3px;
}
.outline-type.insert {
  background: #e6f3ec;
  color: #2b7a57;
}
.outline-type.delete {
  background: #faeae7;
  color: #b24b42;
}
.outline-type.replace {
  background: #faf1dc;
  color: #9e7927;
}
.outline-page {
  font-size: 10px;
  color: #8a99a4;
  font-family: monospace;
}
.outline-status-btn {
  margin-left: auto;
  width: 20px;
  height: 20px;
  border-radius: 50%;
  border: 1px solid #d5dfe6;
  background: #fff;
  color: #b5c1ca;
  display: grid;
  place-items: center;
  padding: 0;
  font-size: 11px;
}
.outline-status-btn:hover {
  border-color: #087c78;
  color: #087c78;
}
.outline-status-btn.confirmed {
  background: #087c78;
  border-color: #087c78;
  color: #fff;
}
.outline-status-btn.flagged {
  background: #d97706;
  border-color: #d97706;
  color: #fff;
}
.outline-snippet {
  font-size: 11px;
  line-height: 1.5;
  overflow: hidden;
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  word-break: break-all;
}
.outline-snippet.left {
  color: #9f463d;
}
.outline-snippet.right {
  color: #266f4d;
}
.outline-snippet small {
  display: inline-block;
  margin-right: 4px;
  opacity: 0.7;
  font-size: 10px;
}
.outline-note {
  margin-top: 4px;
  font-size: 10px;
  color: #8c6b27;
  background: #fef8e7;
  padding: 2px 5px;
  border-radius: 3px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.outline-pager {
  padding: 6px;
  border-top: 1px solid #edf1f4;
  display: flex;
  justify-content: center;
}
</style>
