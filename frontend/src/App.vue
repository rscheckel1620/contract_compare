<script setup lang="ts">
import { onMounted, onUnmounted, ref, watch } from 'vue'
import {
  DocumentCopy,
  Plus,
  UploadFilled,
  Switch,
  Clock,
  User as UserIcon,
  Lock,
  ArrowRight,
  RefreshRight,
  CircleCheck,
  Warning,
  Close,
  Fold,
  Expand,
  EditPen,
} from '@element-plus/icons-vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { api, post, refreshCsrf, upload, ApiError } from './api'
import type { User, Task, Result, UploadedFile, CompareOptionPayload } from './types'
import {
  activeCompareOptionLabels,
  countCustomIgnoreRules,
  defaultCompareOptions,
  parseCompareOptions,
} from './diff'
import DiffView from './components/DiffView.vue'
import Applications from './components/Applications.vue'
import SystemSettings from './components/SystemSettings.vue'

const user = ref<User | null>(null)
const oidcInfo = ref({ enabled: false, displayName: '统一身份登录' })
const initializing = ref(true)
const login = ref({ username: '', password: '' })
const passwords = ref({ oldPassword: '', newPassword: '' })
const changingPassword = ref(false)
const authError = ref('')
const busy = ref(false)
const view = ref<'new' | 'task' | 'users' | 'applications' | 'settings'>('new')
const tasks = ref<Task[]>([])
const selected = ref<Task | null>(null)
const result = ref<Result | null>(null)
const taskLoading = ref(false)
const taskError = ref('')
const name = ref('')
const mode = ref('CONTENT')
const compareOptions = ref<CompareOptionPayload>(defaultCompareOptions())
const customRulesExpanded = ref(false)
const ignorePresets = [
  { label: '内部机密水印', value: '内部机密' },
  { label: '草稿 / DRAFT', value: '/(?i)\\bDRAFT\\b|草稿/' },
  { label: '打印时间', value: '/打印时间[:：]\\s*\\d{4}[-/年]\\d{1,2}[-/月]\\d{1,2}[^\\n]*/' },
  { label: '合同编号行', value: '/^合同编号[:：]\\s*[^\\n]+$/' },
]
const inputTab = ref<'file' | 'paste'>('file')
const pasteTexts = ref<[string, string]>(['', ''])
const autoStartCompare = ref(false)
const recomparing = ref(false)
const sidebarCollapsed = ref(
  typeof localStorage !== 'undefined' && localStorage.getItem('cc:sidebar-collapsed') === '1',
)
const extraction = ref(['AUTO', 'AUTO'])
const textEncoding = ref(['UTF-8', 'UTF-8'])
const files = ref<(File | null)[]>([null, null])
const uploaded = ref<(UploadedFile | null)[]>([null, null])
const progress = ref([0, 0])
const submitting = ref(false)
const submitError = ref('')
const users = ref<User[]>([])
const userDialog = ref(false)
const newUser = ref({ username: '', displayName: '', password: '' })
const usersError = ref('')
const historyQuery = ref('')
const historyStatus = ref('')
const historyDates = ref<string[]>([])
const historyPage = ref(1)
const historyTotal = ref(0)
let historyEpoch = 0
let historyDebounce: ReturnType<typeof setTimeout> | undefined
const isRunning = (t: Task) => ['QUEUED', 'RUNNING', 'CANCEL_REQUESTED'].includes(t.status)
const statusLabels: Record<string, string> = {
  QUEUED: '排队中',
  RUNNING: '处理中',
  CANCEL_REQUESTED: '正在停止',
  CANCELED: '已取消',
  SUCCEEDED: '已完成',
  FAILED: '未完成',
}
const stageLabels: Record<string, string> = {
  QUEUED: '等待处理资源',
  SCANNING: '检查文件安全',
  EXTRACTING: '提取文档文字',
  COMPARING: '对齐条款并计算差异',
  SAVING: '保存比对结果',
  RETRYING: '服务暂不可用，正在自动重试',
  RECOVERING: '恢复处理任务',
}
let poll: ReturnType<typeof setInterval> | undefined
let pollBusy = false
let selectionEpoch = 0
let pending: {
  key: string
  body: {
    leftFileId: string
    rightFileId: string
    mode: string
    name: string
    leftExtractionMode: string
    rightExtractionMode: string
    leftTextEncoding: string
    rightTextEncoding: string
    ignoreHeadersFooters: boolean
    ignoreFootnotes: boolean
    ignoreFullHalfWidth: boolean
    ignorePunctuation: boolean
    ignoreCase: boolean
    ignorePatterns: string
  }
} | null = null

function clearSession() {
  user.value = null
  tasks.value = []
  selected.value = null
  result.value = null
  selectionEpoch++
  historyEpoch++
  historyQuery.value = ''
  historyStatus.value = ''
  historyDates.value = []
  historyPage.value = 1
  historyTotal.value = 0
  users.value = []
  userDialog.value = false
  newUser.value = { username: '', displayName: '', password: '' }
  view.value = 'new'
  pending = null
  files.value = [null, null]
  uploaded.value = [null, null]
}
function errorText(e: unknown) {
  return e instanceof Error ? e.message : '操作失败，请重试'
}
function openPasswordChange() {
  changingPassword.value = true
  authError.value = ''
}
function openUserDialog() {
  userDialog.value = true
  usersError.value = ''
}
function idempotencyKey() {
  return Array.from(crypto.getRandomValues(new Uint8Array(24)), (value) =>
    value.toString(16).padStart(2, '0'),
  ).join('')
}
async function loadTasks() {
  if (!user.value || user.value.mustChangePassword) return
  const epoch = ++historyEpoch
  const params = new URLSearchParams({
    page: String(historyPage.value),
    size: '30',
    query: historyQuery.value,
    status: historyStatus.value,
  })
  if (historyDates.value?.length === 2) {
    params.set('from', new Date(`${historyDates.value[0]}T00:00:00`).toISOString())
    const end = new Date(`${historyDates.value[1]}T00:00:00`)
    end.setDate(end.getDate() + 1)
    params.set('until', end.toISOString())
  }
  const data = await api<{ items: Task[]; total: number }>(`/comparisons/history?${params}`)
  if (epoch === historyEpoch) {
    tasks.value = data.items
    historyTotal.value = data.total
  }
}
watch([historyQuery, historyStatus, historyDates], () => {
  historyPage.value = 1
  if (historyDebounce) clearTimeout(historyDebounce)
  historyDebounce = setTimeout(() => void refreshHistory(), 300)
})
watch(historyPage, () => void refreshHistory())
async function refreshHistory() {
  try {
    await loadTasks()
  } catch (e) {
    ElMessage.error(errorText(e))
  }
}
async function loginSubmit() {
  busy.value = true
  authError.value = ''
  try {
    await refreshCsrf()
    await api('/auth/login', {
      method: 'POST',
      headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
      body: new URLSearchParams(login.value),
    })
    await refreshCsrf()
    user.value = await api<User>('/auth/me')
    login.value.password = ''
    if (!user.value.mustChangePassword) await loadTasks()
  } catch (e) {
    authError.value = errorText(e)
  } finally {
    busy.value = false
  }
}
async function changePassword() {
  busy.value = true
  authError.value = ''
  try {
    await post('/auth/password', passwords.value)
    clearSession()
    changingPassword.value = false
    passwords.value = { oldPassword: '', newPassword: '' }
    await refreshCsrf()
    ElMessage.success('密码已更新，请使用新密码登录')
  } catch (e) {
    authError.value = errorText(e)
  } finally {
    busy.value = false
  }
}
async function logout() {
  try {
    await api('/auth/logout', { method: 'POST' })
    clearSession()
    await refreshCsrf()
  } catch (e) {
    ElMessage.error(errorText(e))
  }
}
async function openTask(t: Task) {
  const epoch = ++selectionEpoch
  selected.value = t
  result.value = null
  view.value = 'task'
  taskError.value = ''
  taskLoading.value = true
  try {
    const latest = await api<Task>(`/comparisons/${t.id}`)
    if (epoch !== selectionEpoch) return
    selected.value = latest
    if (latest.status === 'SUCCEEDED') {
      const data = await api<Result>(`/comparisons/${t.id}/result?limit=1000`)
      while (data.nextCursor && epoch === selectionEpoch) {
        const next = await api<Result>(
          `/comparisons/${t.id}/result?limit=1000&cursor=${encodeURIComponent(data.nextCursor)}`,
        )
        data.rows.push(...next.rows)
        data.nextCursor = next.nextCursor
      }
      if (epoch === selectionEpoch) result.value = data
    }
  } catch (e) {
    if (epoch === selectionEpoch) taskError.value = errorText(e)
  } finally {
    if (epoch === selectionEpoch) taskLoading.value = false
  }
}
async function tick() {
  if (!user.value || user.value.mustChangePassword || pollBusy) return
  pollBusy = true
  try {
    const task = selected.value
    if (task && isRunning(task)) {
      const latest = await api<Task>(`/comparisons/${task.id}`)
      if (selected.value?.id === task.id && view.value === 'task') {
        selected.value = latest
        if (latest.status === 'SUCCEEDED') await openTask(latest)
      }
    }
    if (tasks.value.some(isRunning) || (task && isRunning(task))) await loadTasks()
  } catch (e) {
    if (!(e instanceof ApiError && e.status === 401))
      taskError.value = '连接暂时中断，正在重试。任务会在后台继续处理。'
  } finally {
    pollBusy = false
  }
}
function startNew() {
  selectionEpoch++
  view.value = 'new'
  selected.value = null
  result.value = null
  taskError.value = ''
}
function toggleSidebar() {
  sidebarCollapsed.value = !sidebarCollapsed.value
  try {
    localStorage.setItem('cc:sidebar-collapsed', sidebarCollapsed.value ? '1' : '0')
  } catch {
    // ignore
  }
}
function globalKeyboard(event: KeyboardEvent) {
  if ((event.ctrlKey || event.metaKey) && event.key.toLowerCase() === 'b') {
    event.preventDefault()
    toggleSidebar()
  }
}
function choose(file: File | undefined, index: number) {
  if (!file || submitting.value) return
  if (!/\.(txt|docx|doc|pdf|png|jpe?g)$/i.test(file.name)) {
    ElMessage.warning('支持 TXT、Word、PDF、PNG 和 JPG 文件')
    return
  }
  if (file.size === 0 || file.size > 50 * 1024 * 1024) {
    ElMessage.warning('请选择非空且不超过 50 MiB 的文件')
    return
  }
  files.value[index] = file
  textEncoding.value[index] = 'UTF-8'
  extraction.value[index] = 'AUTO'
  uploaded.value[index] = null
  progress.value[index] = 0
  pending = null
  submitError.value = ''
  if (autoStartCompare.value && files.value[0] && files.value[1]) {
    void compare()
  }
}
function picked(event: Event, index: number) {
  const input = event.target as HTMLInputElement
  if (input.files && input.files.length >= 2) {
    choose(input.files[0], 0)
    choose(input.files[1], 1)
  } else {
    choose(input.files?.[0], index)
  }
  input.value = ''
}
function dropped(event: DragEvent, index: number) {
  event.preventDefault()
  const droppedFiles = event.dataTransfer?.files
  if (!droppedFiles?.length) return
  if (droppedFiles.length >= 2) {
    choose(droppedFiles[0], 0)
    choose(droppedFiles[1], 1)
  } else {
    choose(droppedFiles[0], index)
  }
}
function swapPaste() {
  pasteTexts.value = [pasteTexts.value[1], pasteTexts.value[0]]
}
async function comparePasted() {
  if (!pasteTexts.value[0].trim() || !pasteTexts.value[1].trim() || submitting.value) return
  files.value = [
    new File([pasteTexts.value[0]], '基准粘贴文本.txt', { type: 'text/plain;charset=utf-8' }),
    new File([pasteTexts.value[1]], '待审粘贴文本.txt', { type: 'text/plain;charset=utf-8' }),
  ]
  textEncoding.value = ['UTF-8', 'UTF-8']
  extraction.value = ['AUTO', 'AUTO']
  uploaded.value = [null, null]
  progress.value = [0, 0]
  pending = null
  await compare()
}
function appendIgnorePreset(pattern: string) {
  const existing = compareOptions.value.ignorePatterns
    .split(/\r?\n/)
    .map((l) => l.trim())
    .filter(Boolean)
  if (existing.includes(pattern)) return
  compareOptions.value.ignorePatterns = [...existing, pattern].join('\n')
  customRulesExpanded.value = true
}
function resetCompareOptions() {
  compareOptions.value = defaultCompareOptions()
}
async function recompareTask(options: {
  swap?: boolean
  mode?: string
  options?: CompareOptionPayload
}) {
  const task = selected.value
  if (!task || recomparing.value) return
  recomparing.value = true
  try {
    const swapSides = !!options.swap
    const nextMode = options.mode || task.mode
    const nextOpts = options.options ?? parseCompareOptions(task.configuration)
    const leftFileId = swapSides ? task.rightFileId : task.leftFileId
    const rightFileId = swapSides ? task.leftFileId : task.rightFileId
    const leftExtractionMode = swapSides
      ? task.configuration?.rightExtractionMode || 'AUTO'
      : task.configuration?.leftExtractionMode || 'AUTO'
    const rightExtractionMode = swapSides
      ? task.configuration?.leftExtractionMode || 'AUTO'
      : task.configuration?.rightExtractionMode || 'AUTO'
    const leftTextEncoding = swapSides
      ? task.configuration?.rightTextEncoding || 'UTF-8'
      : task.configuration?.leftTextEncoding || 'UTF-8'
    const rightTextEncoding = swapSides
      ? task.configuration?.leftTextEncoding || 'UTF-8'
      : task.configuration?.rightTextEncoding || 'UTF-8'
    const created = await post<Task>(
      '/comparisons',
      {
        leftFileId,
        rightFileId,
        mode: nextMode,
        name: '',
        leftExtractionMode,
        rightExtractionMode,
        leftTextEncoding,
        rightTextEncoding,
        ...nextOpts,
      },
      { 'Idempotency-Key': idempotencyKey() },
    )
    await loadTasks()
    await openTask(created)
    ElMessage.success(
      swapSides
        ? '已交换基准与待审文件并发起新比对'
        : options.options
          ? '已应用忽略选项并发起新比对'
          : '已切换比对模式并发起新比对',
    )
  } catch (e) {
    ElMessage.error(errorText(e))
  } finally {
    recomparing.value = false
  }
}
async function replaceSideAndCompare(side: 'left' | 'right', file: File) {
  const task = selected.value
  if (!task || recomparing.value) return
  if (!/\.(txt|docx|doc|pdf|png|jpe?g)$/i.test(file.name)) {
    ElMessage.warning('支持 TXT、Word、PDF、PNG 和 JPG 文件')
    return
  }
  if (file.size === 0 || file.size > 50 * 1024 * 1024) {
    ElMessage.warning('请选择非空且不超过 50 MiB 的文件')
    return
  }
  recomparing.value = true
  try {
    const up = await upload(file, () => {})
    const leftFileId = side === 'left' ? up.id : task.leftFileId
    const rightFileId = side === 'right' ? up.id : task.rightFileId
    const created = await post<Task>(
      '/comparisons',
      {
        leftFileId,
        rightFileId,
        mode: task.mode,
        name: '',
        leftExtractionMode: side === 'left' ? 'AUTO' : task.configuration?.leftExtractionMode || 'AUTO',
        rightExtractionMode:
          side === 'right' ? 'AUTO' : task.configuration?.rightExtractionMode || 'AUTO',
        leftTextEncoding: side === 'left' ? 'UTF-8' : task.configuration?.leftTextEncoding || 'UTF-8',
        rightTextEncoding:
          side === 'right' ? 'UTF-8' : task.configuration?.rightTextEncoding || 'UTF-8',
        ...parseCompareOptions(task.configuration),
      },
      { 'Idempotency-Key': idempotencyKey() },
    )
    await loadTasks()
    await openTask(created)
    ElMessage.success(`已替换为 ${file.name} 并开始新比对`)
  } catch (e) {
    ElMessage.error(errorText(e))
  } finally {
    recomparing.value = false
  }
}
function removeFile(index: number) {
  files.value[index] = null
  uploaded.value[index] = null
  progress.value[index] = 0
  pending = null
}
function swap() {
  textEncoding.value = [textEncoding.value[1]!, textEncoding.value[0]!]
  extraction.value = [extraction.value[1]!, extraction.value[0]!]
  files.value = [files.value[1]!, files.value[0]!]
  uploaded.value = [uploaded.value[1]!, uploaded.value[0]!]
  progress.value = [progress.value[1]!, progress.value[0]!]
  pending = null
}
watch(
  [mode, name, extraction, textEncoding, compareOptions],
  () => {
    pending = null
  },
  { deep: true },
)
async function compare() {
  if (!files.value[0] || !files.value[1]) return
  submitting.value = true
  submitError.value = ''
  try {
    for (let i = 0; i < 2; i++)
      if (!uploaded.value[i])
        uploaded.value[i] = await upload(files.value[i]!, (percent) => {
          progress.value[i] = percent
        })
    pending ??= {
      key: idempotencyKey(),
      body: {
        leftFileId: uploaded.value[0]!.id,
        rightFileId: uploaded.value[1]!.id,
        mode: mode.value,
        name: name.value,
        leftExtractionMode: extraction.value[0]!,
        rightExtractionMode: extraction.value[1]!,
        leftTextEncoding: textEncoding.value[0]!,
        rightTextEncoding: textEncoding.value[1]!,
        ...compareOptions.value,
      },
    }
    const task = await post<Task>('/comparisons', pending.body, { 'Idempotency-Key': pending.key })
    await loadTasks()
    await openTask(task)
    pending = null
    files.value = [null, null]
    uploaded.value = [null, null]
    progress.value = [0, 0]
    name.value = ''
  } catch (e) {
    submitError.value = errorText(e)
  } finally {
    submitting.value = false
  }
}
async function cancel() {
  if (selected.value)
    try {
      selected.value = await post<Task>(`/comparisons/${selected.value.id}/cancel`, {})
      await loadTasks()
    } catch (e) {
      ElMessage.error(errorText(e))
    }
}
async function deleteTask() {
  if (!selected.value) return
  try {
    await ElMessageBox.confirm(
      '删除后将立即禁止查看结果、原件和报告，并在后台清理文件。已下载的副本需自行删除。',
      '删除本次比对',
      { type: 'warning', confirmButtonText: '确认删除' },
    )
    await api(`/comparisons/${selected.value.id}`, { method: 'DELETE' })
    startNew()
    await loadTasks()
    ElMessage.success('已删除，后台正在清理文件')
  } catch (e) {
    if (e !== 'cancel' && e !== 'close') ElMessage.error(errorText(e))
  }
}
async function loadUsers() {
  view.value = 'users'
  usersError.value = ''
  try {
    users.value = await api<User[]>('/admin/users')
  } catch (e) {
    usersError.value = errorText(e)
  }
}
async function addUser() {
  busy.value = true
  usersError.value = ''
  try {
    await post('/admin/users', newUser.value)
    userDialog.value = false
    newUser.value = { username: '', displayName: '', password: '' }
    await loadUsers()
    ElMessage.success('用户已创建，首次登录需修改临时密码')
  } catch (e) {
    usersError.value = errorText(e)
  } finally {
    busy.value = false
  }
}
async function toggleUser(u: User) {
  try {
    await post(`/admin/users/${u.id}/enabled`, { enabled: !u.enabled })
    await loadUsers()
  } catch (e) {
    ElMessage.error(errorText(e))
  }
}
async function changeRole(u: User) {
  try {
    const role = u.role === 'ADMIN' ? 'USER' : 'ADMIN'
    await ElMessageBox.confirm(
      `将 ${u.displayName} 设为${role === 'ADMIN' ? '管理员' : '普通用户'}？现有会话将失效。`,
      '修改角色',
      { type: 'warning' },
    )
    await post(`/admin/users/${u.id}/role`, { role })
    await loadUsers()
  } catch (e) {
    if (e !== 'cancel' && e !== 'close') ElMessage.error(errorText(e))
  }
}
async function resetPassword(u: User) {
  try {
    const { value } = await ElMessageBox.prompt(
      `为 ${u.displayName} 设置临时密码；其下次登录必须修改。`,
      '重置密码',
      { inputType: 'password', inputValidator: (v) => (!!v && v.length >= 12) || '至少 12 位' },
    )
    await post(`/admin/users/${u.id}/password`, { password: value })
    ElMessage.success('临时密码已设置，现有会话已失效')
  } catch (e) {
    if (e !== 'cancel' && e !== 'close') ElMessage.error(errorText(e))
  }
}
async function renameTask() {
  const task = selected.value
  if (!task) return
  try {
    const { value } = await ElMessageBox.prompt('输入新的任务名称', '重命名', {
      inputValue: task.name,
      inputValidator: (v) => (!!v?.trim() && v.trim().length <= 200) || '请输入 1–200 字符',
    })
    const updated = await api<Task>(`/comparisons/${task.id}`, {
      method: 'PATCH',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ name: value }),
    })
    if (selected.value?.id === task.id) selected.value = updated
    await loadTasks()
  } catch (e) {
    if (e !== 'cancel' && e !== 'close') ElMessage.error(errorText(e))
  }
}
onMounted(async () => {
  if (new URLSearchParams(location.search).has('auth_error'))
    authError.value = '统一身份登录失败或尚未获准，请联系管理员核对配置与准入规则。'
  void api<typeof oidcInfo.value>('/auth/oidc')
    .then((value) => (oidcInfo.value = value))
    .catch(() => {})
  window.addEventListener('session-expired', clearSession)
  window.addEventListener('keydown', globalKeyboard)
  try {
    await refreshCsrf()
    user.value = await api<User>('/auth/me')
    if (!user.value.mustChangePassword) await loadTasks()
  } catch (e) {
    if (!(e instanceof ApiError && e.status === 401)) authError.value = errorText(e)
  } finally {
    initializing.value = false
  }
  poll = setInterval(() => void tick(), 2500)
})
onUnmounted(() => {
  if (poll) clearInterval(poll)
  if (historyDebounce) clearTimeout(historyDebounce)
  window.removeEventListener('session-expired', clearSession)
  window.removeEventListener('keydown', globalKeyboard)
})
</script>

<template>
  <div v-if="initializing" class="boot-screen">
    <el-icon :size="32"><DocumentCopy /></el-icon><span>正在连接工作台…</span>
  </div>
  <main v-else-if="!user || user.mustChangePassword || changingPassword" class="login-page">
    <section class="login-story">
      <div class="brand">
        <span class="brand-icon"
          ><el-icon><DocumentCopy /></el-icon></span
        ><strong>合同对照</strong><span class="brand-en">CONTRACT COMPARE</span>
      </div>
      <div class="story-content">
        <span class="eyebrow">让每一次文字变化清晰可见</span>
        <h1>两份文件。<br />一屏看清差异。</h1>
        <p>从条款调整到一个数字的变化，<br />在并排视图中找到、核对与追溯。</p>
        <div class="preview-example">
          <div class="example-caption">比对示例 <span>基准 → 待审</span></div>
          <div class="example-row">
            <span>付款期限为 <del>30</del> 日</span><span>付款期限为 <ins>60</ins> 日</span>
          </div>
          <div class="example-row muted">
            <span>双方应按约履行义务。</span><span>双方应按约履行义务。</span>
          </div>
          <div class="example-footer"><i></i> 字符级高亮 · 双栏对齐</div>
        </div>
      </div>
      <footer>私有部署 · 文件访问隔离 · 无开放注册</footer>
    </section>
    <section class="login-panel">
      <div class="login-form">
        <span class="eyebrow">你的合同审核工作台</span>
        <h2>{{ user ? '设置新的登录密码' : '欢迎回来' }}</h2>
        <p>
          {{
            user
              ? '临时密码仅用于首次登录，请为账号设置新密码。'
              : '使用管理员分配的账号登录，开始一次比对。'
          }}
        </p>
        <el-alert v-if="authError" :title="authError" type="error" show-icon :closable="false" />
        <form v-if="!user" @submit.prevent="loginSubmit">
          <label for="username">账号</label
          ><el-input
            id="username"
            v-model="login.username"
            :prefix-icon="UserIcon"
            autocomplete="username"
            placeholder="请输入账号"
            size="large"
          /><label for="password">密码</label
          ><el-input
            id="password"
            v-model="login.password"
            type="password"
            :prefix-icon="Lock"
            show-password
            autocomplete="current-password"
            placeholder="请输入密码"
            size="large"
          /><el-button
            type="primary"
            size="large"
            native-type="submit"
            :loading="busy"
            :disabled="!login.username || !login.password"
            >登录工作台 <el-icon><ArrowRight /></el-icon
          ></el-button>
        </form>
        <a
          v-if="!user && oidcInfo.enabled"
          class="oidc-login"
          href="/oauth2/authorization/organization"
          >{{ oidcInfo.displayName }}</a
        >
        <form v-if="user" @submit.prevent="changePassword">
          <label for="old-password">当前密码</label
          ><el-input
            id="old-password"
            v-model="passwords.oldPassword"
            type="password"
            show-password
            autocomplete="current-password"
            size="large"
          /><label for="new-password">新密码</label
          ><el-input
            id="new-password"
            v-model="passwords.newPassword"
            type="password"
            show-password
            autocomplete="new-password"
            placeholder="至少 12 位"
            size="large"
          /><el-button type="primary" size="large" native-type="submit" :loading="busy"
            >更新密码并重新登录</el-button
          ><el-button text @click="logout">退出登录</el-button>
        </form>
        <div class="login-note">
          <el-icon><Lock /></el-icon
          ><span>账号由管理员创建。如需开通或重置密码，请联系管理员。</span>
        </div>
      </div>
      <span class="version-label">Contract Compare · 0.1 基础版本</span>
    </section>
  </main>
  <div v-else class="app-shell" :class="{ 'sidebar-collapsed': sidebarCollapsed, 'in-workbench': view === 'task' && !!result }">
    <aside v-show="!sidebarCollapsed" class="sidebar">
      <div class="brand">
        <span class="brand-icon"
          ><el-icon><DocumentCopy /></el-icon></span
        ><strong>合同对照</strong>
      </div>
      <span class="sidebar-subtitle">CONTRACT COMPARE</span>
      <el-button type="primary" :icon="Plus" class="new-button" @click="startNew"
        >新建比对</el-button
      >
      <div class="sidebar-section">
        <span>我的比对记录</span
        ><el-button text :icon="RefreshRight" aria-label="刷新记录" @click="refreshHistory" />
      </div>
      <el-input
        v-model="historyQuery"
        placeholder="搜索记录"
        clearable
        size="small"
        aria-label="搜索比对记录"
      />
      <el-select
        v-model="historyStatus"
        clearable
        placeholder="全部状态"
        size="small"
        aria-label="筛选任务状态"
        ><el-option v-for="(label, key) in statusLabels" :key="key" :label="label" :value="key"
      /></el-select>
      <el-date-picker
        v-model="historyDates"
        type="daterange"
        size="small"
        start-placeholder="开始日期"
        end-placeholder="结束日期"
        value-format="YYYY-MM-DD"
        style="width: 100%"
      />
      <nav class="task-list" aria-label="比对历史">
        <button
          v-for="task in tasks"
          :key="task.id"
          class="task-item"
          :class="{ active: selected?.id === task.id && view === 'task' }"
          @click="openTask(task)"
        >
          <span class="task-title">{{ task.name }}</span
          ><span class="task-meta"
            ><i :class="task.status.toLowerCase()"></i>{{ statusLabels[task.status]
            }}<time>{{
              new Date(task.createdAt).toLocaleDateString('zh-CN', {
                month: '2-digit',
                day: '2-digit',
              })
            }}</time></span
          >
        </button>
        <div v-if="!tasks.length" class="history-empty">
          {{ historyQuery ? '未找到相关记录' : '完成首次比对后，记录将显示在这里。' }}
        </div>
      </nav>
      <el-pagination
        v-model:current-page="historyPage"
        :page-size="30"
        :total="historyTotal"
        layout="prev, pager, next"
        :pager-count="5"
        small
        hide-on-single-page
      />
      <div class="sidebar-bottom">
        <button
          v-if="user.role === 'ADMIN'"
          :class="{ active: view === 'users' }"
          @click="loadUsers"
        >
          <el-icon><UserIcon /></el-icon>用户管理</button
        ><button
          v-if="user.role === 'ADMIN'"
          :class="{ active: view === 'applications' }"
          @click="view = 'applications'"
        >
          应用接入</button
        ><button
          v-if="user.role === 'ADMIN'"
          :class="{ active: view === 'settings' }"
          @click="view = 'settings'"
        >
          系统管理</button
        ><span><i></i> 本地私有工作台</span>
      </div>
    </aside>
    <div class="workspace">
      <header class="topbar">
        <div>
          <el-button
            text
            size="small"
            :icon="sidebarCollapsed ? Expand : Fold"
            :aria-label="sidebarCollapsed ? '展开历史记录侧边栏' : '收起历史记录侧边栏'"
            :title="sidebarCollapsed ? '展开侧边栏 (Ctrl+B)' : '收起侧边栏以扩大对比视野 (Ctrl+B)'"
            @click="toggleSidebar"
          />
          <el-button
            v-if="sidebarCollapsed"
            size="small"
            type="primary"
            plain
            :icon="Plus"
            @click="startNew"
            >新建比对</el-button
          >
          <span class="breadcrumb">工作台</span><span>/</span
          ><strong>{{
            view === 'new'
              ? '新建比对'
              : view === 'users'
                ? '用户管理'
                : view === 'applications'
                  ? '应用接入'
                  : view === 'settings'
                    ? '系统管理'
                    : '比对结果'
          }}</strong>
        </div>
        <div class="user-area">
          <span class="avatar">{{ user.displayName.slice(0, 1) }}</span
          ><span>{{ user.displayName }}</span
          ><el-dropdown
            ><el-button text aria-label="账号操作">账号</el-button
            ><template #dropdown
              ><el-dropdown-menu
                ><el-dropdown-item v-if="user.authSource !== 'OIDC'" @click="openPasswordChange"
                  >修改密码</el-dropdown-item
                ><el-dropdown-item @click="logout">退出登录</el-dropdown-item></el-dropdown-menu
              ></template
            ></el-dropdown
          >
        </div>
      </header>
      <main class="main-content" :class="{ 'workbench-main': view === 'task' && !!result }">
        <section v-if="view === 'new'" class="new-comparison">
          <div class="page-heading">
            <div>
              <span class="eyebrow">DOCUMENT COMPARISON</span>
              <h1>开始一次清晰的比对</h1>
              <p>左侧放基准版本，右侧放待审版本。支持同时拖入两份文件，或直接粘贴两段文字即时对比。</p>
            </div>
            <el-radio-group v-model="inputTab" size="small" aria-label="输入方式">
              <el-radio-button value="file"
                ><el-icon><UploadFilled /></el-icon> 上传文件</el-radio-button
              >
              <el-radio-button value="paste"
                ><el-icon><EditPen /></el-icon> 粘贴文本即比</el-radio-button
              >
            </el-radio-group>
          </div>
          <div v-if="inputTab === 'file'" class="upload-pair">
            <div
              v-for="(_, index) in files"
              :key="index"
              class="upload-card"
              :class="{ filled: files[index] }"
              @dragover.prevent
              @drop="dropped($event, index)"
            >
              <div class="upload-card-head">
                <span class="file-letter" :class="{ right: index === 1 }">{{
                  index === 0 ? 'A' : 'B'
                }}</span>
                <div>
                  <h3>{{ index === 0 ? '基准文件' : '待审文件' }}</h3>
                  <p>{{ index === 0 ? '原始版本或上一轮确认的版本' : '需要检查变化的新版本' }}</p>
                </div>
                <el-button
                  v-if="files[index]"
                  text
                  :icon="Close"
                  :disabled="submitting"
                  :aria-label="`移除${index === 0 ? '基准' : '待审'}文件`"
                  @click="removeFile(index)"
                />
              </div>
              <label class="drop-zone" :class="{ disabled: submitting }"
                ><input
                  type="file"
                  accept=".txt,.docx,.doc,.pdf,.png,.jpg,.jpeg"
                  multiple
                  :disabled="submitting"
                  :aria-label="index === 0 ? '上传基准文件' : '上传待审文件'"
                  @change="picked($event, index)"
                /><el-icon :size="34"
                  ><component :is="files[index] ? DocumentCopy : UploadFilled" /></el-icon
                ><strong>{{ files[index]?.name || '拖放 1 或 2 份文件到这里，或点击选择' }}</strong
                ><span>{{
                  files[index]
                    ? `${(files[index]!.size / 1024).toFixed(1)} KB · 点击可替换`
                    : 'TXT / Word / PDF / 图片 · 最大 50 MiB'
                }}</span></label
              ><label
                v-if="files[index]?.name.toLowerCase().endsWith('.txt')"
                class="extraction-option"
                >文字编码<el-select
                  v-model="textEncoding[index]"
                  :disabled="submitting"
                  size="small"
                  :aria-label="index === 0 ? '基准 TXT 编码' : '待审 TXT 编码'"
                >
                  <el-option label="UTF-8（默认）" value="UTF-8" />
                  <el-option label="UTF-16（带 BOM）" value="UTF-16" />
                  <el-option label="UTF-16 小端" value="UTF-16LE" />
                  <el-option label="UTF-16 大端" value="UTF-16BE" />
                  <el-option label="GB18030 / GBK" value="GB18030" /> </el-select></label
              ><label v-else class="extraction-option"
                >文字提取<el-select v-model="extraction[index]" :disabled="submitting" size="small"
                  ><el-option label="自动识别（推荐）" value="AUTO" /><el-option
                    label="强制 OCR（仅 PDF / 图片）"
                    value="OCR" /></el-select></label
              ><el-progress v-if="submitting" :percentage="progress[index]" :stroke-width="4" />
            </div>
            <el-button
              class="swap-button"
              circle
              :icon="Switch"
              :disabled="submitting"
              aria-label="交换两侧文件"
              @click="swap"
            />
          </div>
          <div v-else class="upload-pair paste-pair">
            <div v-for="index in [0, 1] as const" :key="index" class="upload-card paste-card">
              <div class="upload-card-head">
                <span class="file-letter" :class="{ right: index === 1 }">{{
                  index === 0 ? 'A' : 'B'
                }}</span>
                <div>
                  <h3>{{ index === 0 ? '基准文本' : '待审文本' }}</h3>
                  <p>{{ pasteTexts[index].length }} 字符</p>
                </div>
                <el-button
                  v-if="pasteTexts[index]"
                  text
                  size="small"
                  :disabled="submitting"
                  @click="pasteTexts[index] = ''"
                  >清空</el-button
                >
              </div>
              <textarea
                v-model="pasteTexts[index]"
                class="paste-textarea"
                :disabled="submitting"
                :placeholder="
                  index === 0 ? '在此粘贴基准合同或条款文字…' : '在此粘贴修改后的合同或条款文字…'
                "
                :aria-label="index === 0 ? '基准粘贴文本' : '待审粘贴文本'"
              />
            </div>
            <el-button
              class="swap-button"
              circle
              :icon="Switch"
              :disabled="submitting"
              aria-label="交换两侧文本"
              @click="swapPaste"
            />
          </div>
          <section class="settings-panel">
            <div>
              <h3>比对设置</h3>
              <p>默认保留数字、标点、否定词及大小写变化。</p>
            </div>
            <div class="settings-fields">
              <label
                >任务名称 <small>选填</small
                ><el-input
                  v-model="name"
                  :disabled="submitting"
                  maxlength="200"
                  placeholder="例如：服务协议 · 第二轮修改" /></label
              ><label
                >比对模式<el-select v-model="mode" :disabled="submitting"
                  ><el-option label="内容比对（推荐，适合 Word / PDF）" value="CONTENT" />
                  <el-option label="严格文本比对（含换行与空格）" value="STRICT" /><el-option
                    label="忽略行内排版空白"
                    value="IGNORE_WHITESPACE" /></el-select
              ></label>
            </div>
            <p v-if="mode === 'CONTENT'" class="mode-note">
              跨换行、跨段落对齐全文，忽略中文排版空白；保留数字、标点、否定词、大小写及英文词间空格。每处修改均可查看原始文字与来源。
            </p>
            <p v-else-if="mode === 'IGNORE_WHITESPACE'" class="mode-note">
              合并连续行内空白并忽略行首尾空白；保留换行、标点和大小写。此模式显示规范化后的文字。
            </p>
            <div class="ignore-options-box">
              <div class="ignore-options-head">
                <div>
                  <strong>忽略选项 <small>默认全部关闭，按需开启且可在结果中核查被忽略项</small></strong>
                </div>
                <el-button
                  v-if="activeCompareOptionLabels(compareOptions).length"
                  text
                  size="small"
                  :disabled="submitting"
                  @click="resetCompareOptions"
                  >恢复默认</el-button
                >
              </div>
              <div class="ignore-checks">
                <el-tooltip
                  content="Word 按文档结构精确排除页眉/页脚；PDF 与扫描件按页边位置及跨页重复规则保守排除，被忽略项单独列出"
                  placement="top"
                >
                  <el-checkbox
                    v-model="compareOptions.ignoreHeadersFooters"
                    :disabled="submitting"
                    >忽略页眉页脚</el-checkbox
                  >
                </el-tooltip>
                <el-tooltip
                  content="排除 Word 脚注与尾注内容（仍单独列在附加核对信息中）"
                  placement="top"
                >
                  <el-checkbox v-model="compareOptions.ignoreFootnotes" :disabled="submitting"
                    >忽略脚注与尾注</el-checkbox
                  >
                </el-tooltip>
                <el-tooltip
                  content="将全角/半角标点、数字和字母视为一致（如 ，与,、（与(、１与1），避免 Word/PDF/OCR 格式误报"
                  placement="top"
                >
                  <el-checkbox
                    v-model="compareOptions.ignoreFullHalfWidth"
                    :disabled="submitting"
                    >忽略全角/半角差异</el-checkbox
                  >
                </el-tooltip>
                <el-tooltip
                  content="仅关注实质文字与数字变化（仍严格保留 %、‰、￥、$ 等金额及比率符号）"
                  placement="top"
                >
                  <el-checkbox v-model="compareOptions.ignorePunctuation" :disabled="submitting"
                    >忽略标点符号</el-checkbox
                  >
                </el-tooltip>
                <el-tooltip content="忽略英文字母大小写（如 USD 与 usd）" placement="top">
                  <el-checkbox v-model="compareOptions.ignoreCase" :disabled="submitting"
                    >忽略英文大小写</el-checkbox
                  >
                </el-tooltip>
                <el-button
                  text
                  size="small"
                  class="custom-rule-toggle"
                  @click="customRulesExpanded = !customRulesExpanded"
                >
                  {{
                    customRulesExpanded
                      ? '收起自定义忽略规则'
                      : countCustomIgnoreRules(compareOptions.ignorePatterns)
                        ? `自定义忽略规则（已填 ${countCustomIgnoreRules(compareOptions.ignorePatterns)} 条）`
                        : '+ 自定义忽略规则（水印 / 文号 / 时间）'
                  }}
                </el-button>
              </div>
              <div v-if="customRulesExpanded" class="custom-ignore-block">
                <div class="preset-chips">
                  <span>常用模板：</span>
                  <button
                    v-for="preset in ignorePresets"
                    :key="preset.label"
                    type="button"
                    class="preset-chip"
                    :disabled="submitting"
                    @click="appendIgnorePreset(preset.value)"
                  >
                    + {{ preset.label }}
                  </button>
                </div>
                <el-input
                  v-model="compareOptions.ignorePatterns"
                  type="textarea"
                  :rows="3"
                  :disabled="submitting"
                  maxlength="1000"
                  placeholder="每行一条忽略规则：直接输入文字按字面忽略（如：内部机密）；用斜杠包裹按正则忽略（如：/打印时间[:：]\s*\d{4}-\d{2}-\d{2}/）。最多 20 条。"
                  aria-label="自定义忽略规则"
                />
              </div>
            </div>
          </section>
          <el-alert
            v-if="submitError"
            :title="submitError"
            type="error"
            show-icon
            :closable="false"
          />
          <div class="submit-row">
            <div class="submit-left-meta">
              <span
                ><el-icon><Lock /></el-icon> 文件和结果仅当前账号可访问</span
              >
              <el-checkbox v-if="inputTab === 'file'" v-model="autoStartCompare" size="small"
                >选齐两份文件后自动开始比对</el-checkbox
              >
            </div>
            <el-button
              v-if="inputTab === 'file'"
              type="primary"
              size="large"
              :loading="submitting"
              :disabled="!files[0] || !files[1]"
              @click="compare"
              >{{ submitting ? '正在上传并创建任务' : '开始比对' }}<el-icon><ArrowRight /></el-icon
            ></el-button>
            <el-button
              v-else
              type="primary"
              size="large"
              :loading="submitting"
              :disabled="!pasteTexts[0].trim() || !pasteTexts[1].trim()"
              @click="comparePasted"
              >{{ submitting ? '正在创建比对任务' : '立即比对粘贴文本'
              }}<el-icon><ArrowRight /></el-icon
            ></el-button>
          </div>
          <div class="scope-note">
            <el-icon><Warning /></el-icon>
            <p>
              <strong>当前支持范围</strong> 支持 UTF-8 TXT、Word、PDF 和图片。扫描件使用本地
              OCR；低分文字会单独提示核对。比对结果用于定位文字变化，请结合原件完成审核。
            </p>
          </div>
        </section>
        <section v-else-if="view === 'task' && selected" v-loading="taskLoading" class="task-panel">
          <div v-if="!result" class="task-actions">
            <small
              >到期
              {{
                selected.expiresAt ? new Date(selected.expiresAt).toLocaleString('zh-CN') : '—'
              }}</small
            ><el-button text @click="renameTask">重命名</el-button
            ><el-button text type="danger" @click="deleteTask">删除比对</el-button>
          </div>
          <el-alert v-if="taskError" :title="taskError" type="warning" :closable="false" /><DiffView
            v-if="result"
            :result="result"
            :task="selected"
            :recomparing="recomparing"
            @rename="renameTask"
            @delete="deleteTask"
            @recompare="recompareTask"
            @replace-side="replaceSideAndCompare"
          />
          <div v-else-if="!taskLoading" class="task-state">
            <span class="state-icon" :class="selected.status.toLowerCase()"
              ><el-icon :size="42"
                ><component
                  :is="
                    isRunning(selected)
                      ? Clock
                      : selected.status === 'FAILED'
                        ? Warning
                        : CircleCheck
                  " /></el-icon></span
            ><span class="eyebrow">{{ selected.leftFilename }} ↔ {{ selected.rightFilename }}</span>
            <h2>
              {{
                isRunning(selected)
                  ? selected.status === 'CANCEL_REQUESTED'
                    ? '正在停止任务'
                    : stageLabels[selected.stage] || '正在处理文件'
                  : statusLabels[selected.status]
              }}
            </h2>
            <p>
              {{
                selected.errorMessage ||
                (isRunning(selected)
                  ? '可以离开此页面，任务将在后台继续处理。'
                  : '可以回到新建比对，重新选择文件。')
              }}
            </p>
            <el-progress
              v-if="isRunning(selected)"
              :percentage="100"
              :indeterminate="true"
              :show-text="false"
              :duration="3"
              style="width: 280px"
            />
            <div class="task-state-actions">
              <el-button
                v-if="isRunning(selected)"
                :disabled="selected.status === 'CANCEL_REQUESTED'"
                @click="cancel"
                >取消任务</el-button
              ><el-button v-else @click="startNew">新建比对</el-button
              ><el-button :icon="RefreshRight" @click="openTask(selected!)">刷新状态</el-button>
            </div>
            <small>任务编号 {{ selected.id }}</small>
          </div>
        </section>
        <section v-else-if="view === 'users'" class="users-page">
          <div class="page-heading">
            <div>
              <span class="eyebrow">ACCESS MANAGEMENT</span>
              <h1>用户管理</h1>
              <p>由管理员创建账号。停用后，所有已登录会话将失效。</p>
            </div>
            <el-button type="primary" :icon="Plus" @click="openUserDialog">添加用户</el-button>
          </div>
          <el-alert
            v-if="usersError && !userDialog"
            :title="usersError"
            type="error"
            :closable="false"
          /><el-table :data="users" class="users-table"
            ><el-table-column prop="displayName" label="姓名" /><el-table-column
              prop="username"
              label="账号"
            /><el-table-column label="角色"
              ><template #default="{ row }">{{
                row.role === 'ADMIN' ? '超级管理员' : '普通用户'
              }}</template></el-table-column
            ><el-table-column label="状态"
              ><template #default="{ row }"
                ><el-tag :type="row.enabled ? 'success' : 'info'">{{
                  row.enabled ? '启用' : '停用'
                }}</el-tag></template
              ></el-table-column
            ><el-table-column label="来源" width="100"
              ><template #default="{ row }">{{
                row.authSource === 'OIDC' ? '统一身份' : '本地账号'
              }}</template></el-table-column
            ><el-table-column label="操作" width="290"
              ><template #default="{ row }"
                ><el-button
                  text
                  :type="row.enabled ? 'danger' : 'primary'"
                  @click="toggleUser(row)"
                  >{{ row.enabled ? '停用' : '启用' }}</el-button
                ><el-button text @click="changeRole(row)">{{
                  row.role === 'ADMIN' ? '设为用户' : '设为管理员'
                }}</el-button
                ><el-button v-if="row.authSource !== 'OIDC'" text @click="resetPassword(row)"
                  >重置密码</el-button
                ></template
              ></el-table-column
            ></el-table
          >
        </section>
        <Applications v-else-if="view === 'applications'" />
        <SystemSettings v-else-if="view === 'settings'" />
      </main>
    </div>
    <el-dialog v-model="userDialog" title="添加普通用户" width="440px" :close-on-click-modal="false"
      ><el-alert v-if="usersError" :title="usersError" type="error" :closable="false" /><el-form
        label-position="top"
        @submit.prevent="addUser"
        ><el-form-item label="显示名"
          ><el-input v-model="newUser.displayName" maxlength="100" /></el-form-item
        ><el-form-item label="账号"
          ><el-input
            v-model="newUser.username"
            placeholder="3–64 位字母、数字、点、短横线或下划线" /></el-form-item
        ><el-form-item label="临时密码"
          ><el-input
            v-model="newUser.password"
            type="password"
            show-password
            placeholder="至少 12 位，首次登录必须修改"
            autocomplete="new-password" /></el-form-item></el-form
      ><template #footer
        ><el-button @click="userDialog = false">取消</el-button
        ><el-button type="primary" :loading="busy" @click="addUser">创建用户</el-button></template
      ></el-dialog
    >
  </div>
</template>
