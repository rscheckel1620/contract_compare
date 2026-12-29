<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { Download, MoreFilled, InfoFilled, Switch, Filter, CopyDocument } from '@element-plus/icons-vue'
import type { Result, Task, Side, Source, CompareOptionPayload } from '../types'
import {
  activeCompareOptionLabels,
  defaultCompareOptions,
  parseCompareOptions,
} from '../diff'

const props = defineProps<{
  task: Task
  result: Result
  reporting: boolean
  recognitionUsed: boolean
  lowConfidence: number
  differenceType: string
  reviewStats?: { total: number; confirmed: number; flagged: number; pending: number }
  recomparing?: boolean
}>()
const emit = defineEmits<{
  export: []
  download: []
  copySummary: [onlyFlagged: boolean]
  rename: []
  delete: []
  preview: [side: 'left' | 'right', source: Side]
  'update:differenceType': [value: string]
  recompare: [options: { swap?: boolean; mode?: string; options?: CompareOptionPayload }]
}>()
const modeLabels: Record<string, string> = {
  CONTENT: '全文内容比对',
  STRICT: '严格文本比对',
  IGNORE_WHITESPACE: '忽略行内排版空白',
}
const opened = ref(false)
const active = ref('hidden')
const optionsPopoverOpen = ref(false)
const draftOptions = ref<CompareOptionPayload>(parseCompareOptions(props.task.configuration))
watch(
  () => props.task.id,
  () => {
    draftOptions.value = parseCompareOptions(props.task.configuration)
    optionsPopoverOpen.value = false
  },
)
watch(optionsPopoverOpen, (open) => {
  if (open) draftOptions.value = parseCompareOptions(props.task.configuration)
})
const currentOptions = computed(() => parseCompareOptions(props.task.configuration))
const activeOptionLabels = computed(() => activeCompareOptionLabels(currentOptions.value))
const headersFooters = computed(() =>
  (props.result.layoutItems || []).filter((item) => item.source.method === 'HEADER_FOOTER'),
)
const footnotes = computed(() =>
  (props.result.layoutItems || []).filter((item) => item.source.method === 'FOOTNOTE_ENDNOTE'),
)
const ignoredRules = computed(() =>
  (props.result.layoutItems || []).filter((item) => item.source.method === 'IGNORED_RULE'),
)
const hidden = computed(() =>
  (props.result.layoutItems || []).filter((item) => item.source.method === 'HIDDEN_TEXT'),
)
const pages = computed(() =>
  (props.result.layoutItems || []).filter((item) => item.source.method === 'PAGE_NUMBER'),
)
const entries = computed(() => {
  switch (active.value) {
    case 'headersFooters':
      return headersFooters.value
    case 'footnotes':
      return footnotes.value
    case 'ignoredRules':
      return ignoredRules.value
    case 'hidden':
      return hidden.value
    default:
      return pages.value
  }
})
const supplements = computed(() => {
  const list: { id: string; label: string; shortLabel: string; count: number; unit: string; attention?: boolean }[] = []
  if (headersFooters.value.length || currentOptions.value.ignoreHeadersFooters) {
    list.push({
      id: 'headersFooters',
      label: '已忽略页眉页脚',
      shortLabel: '页眉页脚',
      count: headersFooters.value.length,
      unit: '项',
    })
  }
  if (footnotes.value.length || currentOptions.value.ignoreFootnotes) {
    list.push({
      id: 'footnotes',
      label: '已忽略脚注尾注',
      shortLabel: '脚注尾注',
      count: footnotes.value.length,
      unit: '项',
    })
  }
  if (ignoredRules.value.length || currentOptions.value.ignorePatterns.trim()) {
    list.push({
      id: 'ignoredRules',
      label: '自定义规则忽略',
      shortLabel: '规则忽略',
      count: ignoredRules.value.length,
      unit: '项',
    })
  }
  if (hidden.value.length) {
    list.push({
      id: 'hidden',
      label: '隐藏文字',
      shortLabel: '隐藏文字',
      count: hidden.value.length,
      unit: '项',
      attention: true,
    })
  }
  if (pages.value.length) {
    list.push({
      id: 'pages',
      label: '页码信息',
      shortLabel: '页码',
      count: pages.value.length,
      unit: '项',
    })
  }
  if (props.result.warnings.length) {
    list.push({
      id: 'notes',
      label: '解析与核对说明',
      shortLabel: '说明',
      count: props.result.warnings.length,
      unit: '条',
    })
  }
  return list
})
function show(id: string) {
  active.value = id
  opened.value = true
}
function applyOptionsAndRecompare() {
  optionsPopoverOpen.value = false
  emit('recompare', { options: { ...draftOptions.value } })
}
function clearDraftOptions() {
  draftOptions.value = defaultCompareOptions()
}
function command(value: string) {
  if (value === 'rename') emit('rename')
  else if (value === 'delete') emit('delete')
  else if (value === 'download') emit('download')
  else if (value === 'copy-all') emit('copySummary', false)
  else if (value === 'copy-flagged') emit('copySummary', true)
  else if (value === 'swap') emit('recompare', { swap: true })
  else if (value.startsWith('mode:')) emit('recompare', { mode: value.slice(5) })
}
function date(value: string | null | undefined) {
  return value ? new Date(value).toLocaleString('zh-CN', { hour12: false }) : '—'
}
function section(source: Source) {
  if (source.page > 0) return `原文件第 ${source.page} 页`
  return `Word ${source.location.split('/')[0]?.trim() || '文档'}`
}
function internalLocation(source: Source) {
  return source.location
    .replace(/\s*\/\s*(隐藏文字|自动页码)$/, '')
    .split(/\s*\/\s*/)
    .map((part) => (/^\d+$/.test(part) ? `第 ${part} 个结构项` : part))
    .join(' · ')
}
function previewPage(item: NonNullable<Result['layoutItems']>[number]) {
  opened.value = false
  emit('preview', item.side, { line: 0, text: item.text, spans: [], source: item.source })
}
function toggleType(type: string) {
  emit('update:differenceType', props.differenceType === type ? 'ALL' : type)
}
</script>

<template>
  <section class="result-card compact-overview" aria-label="比对结果概览">
    <header class="compact-overview-row">
      <div class="compact-title-group">
        <span class="completed-dot" title="比对已完成" />
        <h2 :title="task.name">{{ task.name }}</h2>
        <el-dropdown trigger="click" @command="command">
          <button
            type="button"
            class="mode-badge mode-switcher"
            :disabled="recomparing"
            title="点击切换模式并重新比对（复用已上传文件，生成新任务）"
          >
            {{ modeLabels[task.mode] || task.mode }} ▾
          </button>
          <template #dropdown>
            <el-dropdown-menu>
              <el-dropdown-item
                v-for="(label, key) in modeLabels"
                :key="key"
                :command="`mode:${key}`"
                :disabled="key === task.mode"
                >以「{{ label }}」重比</el-dropdown-item
              >
            </el-dropdown-menu>
          </template>
        </el-dropdown>
        <el-popover
          v-model:visible="optionsPopoverOpen"
          placement="bottom-start"
          :width="360"
          trigger="click"
        >
          <template #reference>
            <button
              type="button"
              class="mode-badge mode-switcher options-trigger"
              :class="{ 'has-active': activeOptionLabels.length > 0 }"
              :disabled="recomparing"
              :title="
                activeOptionLabels.length
                  ? `当前已启用：${activeOptionLabels.join('、')}（点击调整并重比）`
                  : '配置忽略页眉页脚、全半角、标点、大小写或水印规则并快速重比'
              "
            >
              <el-icon><Filter /></el-icon>
              <span>{{
                activeOptionLabels.length ? `忽略项 ${activeOptionLabels.length}` : '忽略选项'
              }}</span>
            </button>
          </template>
          <div class="quick-options-popover">
            <header>
              <strong>比对忽略选项</strong>
              <el-button text size="small" @click="clearDraftOptions">全部关闭</el-button>
            </header>
            <div class="quick-options-list">
              <el-checkbox v-model="draftOptions.ignoreHeadersFooters"
                >忽略页眉页脚（Word 精确 / PDF 跨页重复）</el-checkbox
              >
              <el-checkbox v-model="draftOptions.ignoreFootnotes">忽略 Word 脚注与尾注</el-checkbox>
              <el-checkbox v-model="draftOptions.ignoreFullHalfWidth"
                >忽略全角/半角差异（如 ，/,、（/(）</el-checkbox
              >
              <el-checkbox v-model="draftOptions.ignorePunctuation"
                >忽略标点符号（保留 % 及货币符号）</el-checkbox
              >
              <el-checkbox v-model="draftOptions.ignoreCase">忽略英文大小写</el-checkbox>
            </div>
            <label class="quick-patterns-label">
              <span>自定义忽略规则（每行一条，支持 /正则/）</span>
              <el-input
                v-model="draftOptions.ignorePatterns"
                type="textarea"
                :rows="3"
                maxlength="1000"
                placeholder="例如：&#10;内部机密&#10;/打印时间[:：]\s*\d{4}-\d{2}-\d{2}/"
              />
            </label>
            <footer>
              <small>复用当前文件发起新比对</small>
              <div>
                <el-button size="small" @click="optionsPopoverOpen = false">取消</el-button>
                <el-button
                  type="primary"
                  size="small"
                  :loading="recomparing"
                  @click="applyOptionsAndRecompare"
                  >应用并重比</el-button
                >
              </div>
            </footer>
          </div>
        </el-popover>
      </div>

      <div class="summary-strip compact-summary">
        <strong
          @click="emit('update:differenceType', 'ALL')"
          title="点击显示全部差异类型"
          >{{ result.summary.total }}
          <small>{{ task.mode === 'CONTENT' ? '处正文差异' : '处文本差异' }}</small></strong
        >
        <button
          type="button"
          class="legend insert"
          :class="{ active: differenceType === 'INSERT' }"
          @click="toggleType('INSERT')"
        >
          新增 <b>{{ result.summary.inserted }}</b>
        </button>
        <button
          type="button"
          class="legend delete"
          :class="{ active: differenceType === 'DELETE' }"
          @click="toggleType('DELETE')"
        >
          删除 <b>{{ result.summary.deleted }}</b>
        </button>
        <button
          type="button"
          class="legend replace"
          :class="{ active: differenceType === 'REPLACE' }"
          @click="toggleType('REPLACE')"
        >
          修改 <b>{{ result.summary.replaced }}</b>
        </button>
        <span v-if="reviewStats && reviewStats.total > 0" class="review-chip">
          已核对 {{ reviewStats.confirmed }}/{{ reviewStats.total }}
        </span>
      </div>

      <div v-if="supplements.length" class="result-supplements compact-supplements">
        <button
          v-for="item in supplements"
          :key="item.id"
          type="button"
          class="supplement-entry compact-pill"
          :class="{ attention: item.attention && item.count }"
          :aria-label="`${item.label}，${item.count} ${item.unit}，查看详情`"
          @click="show(item.id)"
        >
          {{ item.shortLabel }}
          <b>{{ item.count }}</b>
        </button>
      </div>

      <div class="result-header-actions compact-actions">
        <el-button
          size="small"
          plain
          :icon="Switch"
          :loading="recomparing"
          title="交换基准与待审文件并重新比对（无需重新上传）"
          @click="emit('recompare', { swap: true })"
          >交换重比</el-button
        >
        <el-button
          type="primary"
          size="small"
          :icon="Download"
          :loading="reporting"
          title="下载 HTML 报告，可离线打开"
          @click="emit('export')"
          >导出报告</el-button
        >
        <el-dropdown trigger="click" @command="command">
          <el-button size="small" :icon="MoreFilled" aria-label="更多结果操作">更多</el-button>
          <template #dropdown>
            <el-dropdown-menu>
              <el-dropdown-item disabled class="meta-menu-item">
                完成 {{ date(task.completedAt || task.createdAt) }}
              </el-dropdown-item>
              <el-dropdown-item v-if="task.expiresAt" disabled class="meta-menu-item">
                保留至 {{ date(task.expiresAt) }}
              </el-dropdown-item>
              <el-dropdown-item command="copy-all" divided :icon="CopyDocument"
                >复制差异清单（Markdown）</el-dropdown-item
              >
              <el-dropdown-item
                v-if="reviewStats && reviewStats.flagged > 0"
                command="copy-flagged"
                >仅复制待复核清单（{{ reviewStats.flagged }}）</el-dropdown-item
              >
              <el-dropdown-item command="rename" divided>重命名</el-dropdown-item>
              <el-dropdown-item command="download">下载结果数据（JSON）</el-dropdown-item>
              <el-dropdown-item command="delete" divided class="result-delete-action"
                >删除比对</el-dropdown-item
              >
            </el-dropdown-menu>
          </template>
        </el-dropdown>
      </div>
    </header>
    <div v-if="recognitionUsed" class="result-quality-note compact-quality-note" role="note">
      <el-icon><InfoFilled /></el-icon>
      <span
        >本次包含图片识别文字。{{
          lowConfidence ? `有 ${lowConfidence} 个低置信度区域需要核对，` : ''
        }}请结合原件检查识别结果、签名和印章。</span
      >
    </div>
  </section>

  <el-drawer
    v-model="opened"
    title="附加信息与核对说明"
    size="min(680px, 94vw)"
    class="result-detail-drawer"
  >
    <el-tabs v-model="active" aria-label="附加核对分类">
      <el-tab-pane
        v-if="headersFooters.length || currentOptions.ignoreHeadersFooters"
        :label="`页眉页脚（${headersFooters.length}）`"
        name="headersFooters"
      />
      <el-tab-pane
        v-if="footnotes.length || currentOptions.ignoreFootnotes"
        :label="`脚注尾注（${footnotes.length}）`"
        name="footnotes"
      />
      <el-tab-pane
        v-if="ignoredRules.length || currentOptions.ignorePatterns.trim()"
        :label="`规则忽略（${ignoredRules.length}）`"
        name="ignoredRules"
      />
      <el-tab-pane :label="`隐藏文字（${hidden.length}）`" name="hidden" />
      <el-tab-pane :label="`页码信息（${pages.length}）`" name="pages" />
      <el-tab-pane :label="`解析说明（${result.warnings.length}）`" name="notes" />
    </el-tabs>
    <template v-if="active !== 'notes'">
      <div class="supplement-explanation">
        <h3>
          {{
            active === 'headersFooters'
              ? '已忽略的页眉与页脚'
              : active === 'footnotes'
                ? '已忽略的脚注与尾注'
                : active === 'ignoredRules'
                  ? '自定义规则忽略的内容'
                  : active === 'hidden'
                    ? '什么是隐藏文字？'
                    : '这里的数字代表什么？'
          }}
        </h3>
        <p v-if="active === 'headersFooters'">
          本次任务开启了“忽略页眉页脚”。Word 按文档结构精确排除页眉/页脚，PDF
          与扫描件按页边位置及跨页重复规则保守排除。被排除的全部内容列于下方，方便确认未误漏正文。
        </p>
        <p v-else-if="active === 'footnotes'">
          本次任务开启了“忽略脚注与尾注”。下方列出两份 Word
          文档中被排除出正文比对的脚注与尾注内容，便于单独核查。
        </p>
        <p v-else-if="active === 'ignoredRules'">
          本次任务配置了自定义忽略规则（水印、固定文号、打印时间等）。下方完整列出被规则命中的整行或行内片段，确保所有忽略透明可追溯。
        </p>
        <p v-else-if="active === 'hidden'">
          这是 Word
          中设置了“隐藏”格式的文字，通常不显示或打印，但仍保存在文件内。本次将其单独列出，未计入正文差异。
        </p>
        <template v-else>
          <p>
            Word 显示的是页眉、页脚中页码相关自动域当次读取到的值；PDF
            显示的是识别出的连续页码。这些数字未计入正文差异。
          </p>
          <p>
            Word
            的一个页脚字段可能用于多页。读取值可能在格式转换时重算，不能仅凭这里的数字判断总页数，也不表示删除或新增了多少页。
          </p>
        </template>
        <p class="supplement-explanation-foot">
          下方按文件分别列出，出现两条记录不代表两侧内容不同。
        </p>
      </div>
      <div v-for="name in ['left', 'right'] as const" :key="name" class="supplement-file">
        <header>
          <span class="file-letter" :class="{ right: name === 'right' }">{{
            name === 'left' ? 'A' : 'B'
          }}</span>
          <div>
            <small>{{ name === 'left' ? '基准文件' : '待审文件' }}</small
            ><strong>{{ name === 'left' ? task.leftFilename : task.rightFilename }}</strong>
          </div>
          <a
            :href="`/api/v1/files/${name === 'left' ? task.leftFileId : task.rightFileId}/content`"
            target="_blank"
            rel="noopener"
            >下载原件</a
          >
        </header>
        <p v-if="!entries.some((item) => item.side === name)" class="supplement-empty">
          此文件未命中该类附加记录。
        </p>
        <article
          v-for="(item, index) in entries.filter((item) => item.side === name)"
          :key="index"
          class="supplement-record"
        >
          <div class="supplement-record-label">
            <span>{{ section(item.source) }}</span
            ><el-button v-if="item.source.page > 0" text size="small" @click="previewPage(item)"
              >查看所在页</el-button
            >
          </div>
          <div class="supplement-value">
            <span>{{
              active === 'headersFooters'
                ? '页眉/页脚内容'
                : active === 'footnotes'
                  ? '脚注/尾注内容'
                  : active === 'ignoredRules'
                    ? '已忽略片段'
                    : active === 'hidden'
                      ? '隐藏的内容'
                      : item.source.page > 0
                        ? '页面上的页码'
                        : '自动域读取值'
            }}</span>
            <pre>{{ item.text }}</pre>
          </div>
          <p v-if="active === 'ignoredRules'" class="supplement-reason-note">{{ item.reason }}</p>
          <details v-if="item.source.page === 0" class="supplement-location">
            <summary>位置说明</summary>
            <p>
              {{
                internalLocation(item.source)
              }}。结构项按文档内的段落、表格等顺序编号，包含空段落；这是内部定位编号，不是页码或行号。
            </p>
          </details>
        </article>
      </div>
      <p v-if="active === 'hidden' && hidden.length" class="supplement-help">
        核对方法：下载原件，在 Word 中显示隐藏文字后检查。原文页面预览通常不会显示这些隐藏内容。
      </p>
    </template>
    <template v-else>
      <div class="supplement-explanation">
        <h3>本次读取范围与注意事项</h3>
        <p>
          这些说明帮助判断比对覆盖了哪些内容，以及哪些内容仍需检查原件；说明条数不代表错误数或差异数。
        </p>
      </div>
      <ol v-if="result.warnings.length" class="parsing-note-list">
        <li v-for="note in result.warnings" :key="note">{{ note }}</li>
      </ol>
      <p v-else class="supplement-empty">本次没有额外解析说明。</p>
    </template>
  </el-drawer>
</template>

<style scoped>
.compact-overview {
  background: #fff;
  border-bottom: 1px solid #dfe7ec;
  flex-shrink: 0;
}
.compact-overview-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px 14px;
  padding: 8px 14px;
}
.compact-title-group {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
  max-width: 340px;
}
.completed-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: #239482;
  flex-shrink: 0;
}
.compact-title-group h2 {
  font-size: 14px;
  font-weight: 600;
  color: #1e3744;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  margin: 0;
}
.mode-badge {
  background: #f1f5f7;
  border: 1px solid #dfe7ec;
  padding: 2px 7px;
  border-radius: 4px;
  color: #546978;
  font-size: 11px;
  white-space: nowrap;
}
.mode-switcher:hover {
  border-color: #88bcb5;
  color: #087c78;
  background: #eff8f6;
}
.options-trigger {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  cursor: pointer;
}
.options-trigger.has-active {
  border-color: #88bcb5;
  background: #e9f6f3;
  color: #087c78;
  font-weight: 600;
}
.quick-options-popover header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 8px;
}
.quick-options-popover header strong {
  font-size: 13px;
  color: #1e3744;
}
.quick-options-list {
  display: flex;
  flex-direction: column;
  gap: 4px;
  margin-bottom: 10px;
}
.quick-options-list :deep(.el-checkbox) {
  height: auto;
  margin-right: 0;
  white-space: normal;
  align-items: flex-start;
}
.quick-options-list :deep(.el-checkbox__label) {
  font-size: 12px;
  line-height: 1.5;
  white-space: normal;
}
.quick-patterns-label {
  display: flex;
  flex-direction: column;
  gap: 5px;
  font-size: 11px;
  color: #5b707e;
  margin-bottom: 12px;
}
.quick-options-popover footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}
.quick-options-popover footer small {
  font-size: 11px;
  color: #8395a1;
}
.supplement-reason-note {
  margin: 4px 0 0;
  font-size: 11px;
  color: #6a7d8a;
}
.compact-summary {
  display: flex;
  align-items: center;
  gap: 6px;
  margin: 0;
}
.compact-summary > strong {
  font-size: 16px;
  color: #213d48;
  cursor: pointer;
  margin-right: 4px;
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}
.compact-summary > strong small {
  font-size: 11px;
  font-weight: 400;
  color: #6c7f8c;
}
.compact-summary .legend {
  border: 1px solid transparent;
  padding: 2px 7px;
  font-size: 11px;
  border-radius: 4px;
  cursor: pointer;
}
.compact-summary .legend.active {
  border-color: currentColor;
  font-weight: 600;
}
.compact-summary .legend b {
  margin-left: 3px;
  font-variant-numeric: tabular-nums;
}
.review-chip {
  font-size: 11px;
  color: #087c78;
  background: #eaf5f3;
  padding: 2px 7px;
  border-radius: 10px;
  white-space: nowrap;
}
.compact-supplements {
  display: flex;
  align-items: center;
  gap: 5px;
}
.compact-pill {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 2px 8px;
  border: 1px solid #e0e7ec;
  border-radius: 12px;
  background: #f9fbfc;
  color: #4f6675;
  font-size: 11px;
  white-space: nowrap;
}
.compact-pill:hover {
  border-color: #88bcb5;
  background: #f0f9f7;
}
.compact-pill.attention {
  border-color: #ebd19a;
  background: #fffaf0;
  color: #8e6421;
}
.compact-pill b {
  font-variant-numeric: tabular-nums;
}
.compact-actions {
  margin-left: auto;
  display: flex;
  align-items: center;
  gap: 6px;
  flex-shrink: 0;
}
.compact-quality-note {
  display: flex;
  gap: 6px;
  align-items: center;
  background: #fff8eb;
  color: #856627;
  padding: 5px 14px;
  font-size: 11px;
  border-top: 1px solid #f5e6c4;
}
.meta-menu-item {
  font-size: 11px !important;
  color: #7d8f9b !important;
  cursor: default !important;
}
.supplement-explanation {
  background: #f3f7f9;
  border-radius: 8px;
  padding: 16px 18px;
  margin: 6px 0 22px;
}
.supplement-explanation h3 {
  margin: 0 0 10px;
  font-size: 14px;
  color: #314e5d;
}
.supplement-explanation p {
  margin: 8px 0 0;
  font-size: 12px;
  line-height: 1.9;
  color: #597180;
}
.supplement-explanation .supplement-explanation-foot {
  color: #8b702f;
}
.supplement-file {
  border: 1px solid #dfe7ed;
  border-radius: 8px;
  margin-bottom: 16px;
  overflow: hidden;
}
.supplement-file header {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 14px 16px;
  background: #fafcfd;
  border-bottom: 1px solid #edf1f4;
}
.supplement-file header > div {
  flex: 1;
  min-width: 0;
}
.supplement-file header small {
  display: block;
  margin-bottom: 3px;
  font-size: 10px;
  color: #8b9ba6;
}
.supplement-file header strong {
  display: block;
  font-size: 12px;
  color: #405866;
  overflow-wrap: anywhere;
}
.supplement-file header a {
  font-size: 11px;
  color: #2b827a;
  flex-shrink: 0;
}
.supplement-record {
  padding: 12px 16px;
}
.supplement-record + .supplement-record {
  border-top: 1px solid #edf1f4;
}
.supplement-record-label {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 11px;
  color: #7c8c97;
}
.supplement-value {
  display: flex;
  align-items: baseline;
  gap: 18px;
  margin: 10px 0;
}
.supplement-value > span {
  color: #687d8b;
  font-size: 12px;
  flex-shrink: 0;
}
.supplement-value pre {
  margin: 0;
  font-family: inherit;
  font-size: 17px;
  color: #233f4e;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
  min-width: 0;
}
.supplement-location {
  color: #85939d;
  font-size: 11px;
  line-height: 1.8;
}
.supplement-location summary {
  cursor: pointer;
}
.supplement-location p {
  margin: 8px 0 0;
}
.supplement-empty {
  padding: 16px;
  font-size: 12px;
  color: #8b99a3;
}
.supplement-help {
  font-size: 12px;
  color: #7b6b43;
  line-height: 1.9;
  margin: 18px 0;
}
.parsing-note-list {
  margin: 0;
  padding-left: 25px;
  color: #4d6777;
}
.parsing-note-list li {
  font-size: 13px;
  line-height: 1.9;
  padding: 0 6px 16px;
}
</style>
