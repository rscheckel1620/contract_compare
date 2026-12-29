<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { api, post } from '../api'
interface Application {
  id: string
  name: string
  enabled: boolean
  read_per_minute: number
  write_per_minute: number
  active_limit: number
}
interface Key {
  id: string
  prefix: string
  scopes: string
  expires_at: string
  revoked: boolean
}
const applications = ref<Application[]>([]),
  error = ref(''),
  busy = ref(false),
  dialog = ref(false)
const issued = ref(''),
  issuedExpiry = ref(''),
  selected = ref<Application | null>(null),
  keys = ref<Key[]>([])
const scopes = [
  'files:write',
  'files:read',
  'comparisons:write',
  'comparisons:read',
  'reports:read',
  'resources:delete',
]
const labels: Record<string, string> = {
  'files:write': '上传文件',
  'files:read': '读取文件',
  'comparisons:write': '创建和取消比对',
  'comparisons:read': '读取比对结果',
  'reports:read': '下载报告',
  'resources:delete': '删除资源',
}
const form = ref({
  name: '',
  scopes: scopes.filter((s) => s !== 'resources:delete'),
  validDays: 90,
  readPerMinute: 60,
  writePerMinute: 20,
  activeLimit: 5,
})
function message(e: unknown) {
  return e instanceof Error ? e.message : '操作失败'
}
async function load() {
  try {
    applications.value = await api('/admin/applications')
  } catch (e) {
    error.value = message(e)
  }
}
async function create() {
  busy.value = true
  error.value = ''
  try {
    const data = await post<{ apiKey: string; expiresAt: string }>(
      '/admin/applications',
      form.value,
    )
    issued.value = data.apiKey
    issuedExpiry.value = data.expiresAt
    dialog.value = false
    await load()
  } catch (e) {
    error.value = message(e)
  } finally {
    busy.value = false
  }
}
async function inspect(app: Application) {
  selected.value = app
  try {
    keys.value = await api(`/admin/applications/${app.id}/keys`)
  } catch (e) {
    error.value = message(e)
  }
}
async function toggle(app: Application) {
  try {
    if (app.enabled)
      await ElMessageBox.confirm(
        '停用后，应用的全部密钥将立即失效，未完成的任务将请求取消。',
        '停用应用',
        { type: 'warning' },
      )
    await post(`/admin/applications/${app.id}/enabled`, { enabled: !app.enabled })
    await load()
  } catch (e) {
    if (e !== 'cancel' && e !== 'close') error.value = message(e)
  }
}
async function revoke(key: Key) {
  if (!selected.value) return
  try {
    await ElMessageBox.confirm('撤销后，该密钥将立即失效。', '撤销密钥', { type: 'warning' })
    await api(`/admin/applications/${selected.value.id}/keys/${key.id}`, { method: 'DELETE' })
    await inspect(selected.value)
  } catch (e) {
    if (e !== 'cancel' && e !== 'close') error.value = message(e)
  }
}
async function rotate() {
  if (!selected.value) return
  try {
    await ElMessageBox.confirm(
      '此应用的旧密钥将全部失效。新密钥只显示一次，请及时保存并更新接入系统。',
      '轮换密钥',
      { type: 'warning' },
    )
    const data = await post<{ apiKey: string; expiresAt: string }>(
      `/admin/applications/${selected.value.id}/rotate`,
      {
        scopes: keys.value.find((k) => !k.revoked)?.scopes.split(' ') || form.value.scopes,
        validDays: 90,
      },
    )
    issued.value = data.apiKey
    issuedExpiry.value = data.expiresAt
    await inspect(selected.value)
  } catch (e) {
    if (e !== 'cancel' && e !== 'close') error.value = message(e)
  }
}
async function copy() {
  try {
    await navigator.clipboard.writeText(issued.value)
    ElMessage.success('密钥已复制')
  } catch {
    ElMessage.info('请手动选择并复制密钥')
  }
}
onMounted(load)
</script>
<template>
  <section class="users-page">
    <div class="page-heading">
      <div>
        <span class="eyebrow">API INTEGRATION</span>
        <h1>应用接入</h1>
        <p>每个应用拥有独立文件和任务。密钥权限、有效期和配额分别控制。</p>
      </div>
      <el-button type="primary" @click="dialog = true">创建应用</el-button>
    </div>
    <el-alert v-if="error" :title="error" type="error" :closable="false" />
    <el-table :data="applications"
      ><el-table-column prop="name" label="应用名称" /><el-table-column label="每分钟读／写"
        ><template #default="{ row }"
          >{{ row.read_per_minute }} / {{ row.write_per_minute }}</template
        ></el-table-column
      ><el-table-column prop="active_limit" label="未完成任务上限" /><el-table-column label="状态"
        ><template #default="{ row }"
          ><el-tag :type="row.enabled ? 'success' : 'info'">{{
            row.enabled ? '启用' : '停用'
          }}</el-tag></template
        ></el-table-column
      ><el-table-column label="操作"
        ><template #default="{ row }"
          ><el-button text @click="inspect(row)">管理密钥</el-button
          ><el-button text :type="row.enabled ? 'danger' : 'primary'" @click="toggle(row)">{{
            row.enabled ? '停用' : '启用'
          }}</el-button></template
        ></el-table-column
      ></el-table
    >
    <p class="muted">
      接入文档：<a href="/api/swagger" target="_blank" rel="noopener">OpenAPI 交互文档</a> ·
      调用时使用 Authorization: Bearer &lt;API Key&gt;。
    </p>
    <el-dialog v-model="dialog" title="创建 API 应用" width="560px">
      <el-form label-position="top"
        ><el-form-item label="应用名称"
          ><el-input v-model="form.name" maxlength="100" /></el-form-item
        ><el-form-item label="允许的操作"
          ><el-checkbox-group v-model="form.scopes"
            ><el-checkbox v-for="scope in scopes" :key="scope" :value="scope">{{
              labels[scope]
            }}</el-checkbox></el-checkbox-group
          ></el-form-item
        ><el-form-item label="密钥有效天数"
          ><el-input-number v-model="form.validDays" :min="1" :max="365" /></el-form-item
        ><el-form-item label="每分钟读取上限"
          ><el-input-number v-model="form.readPerMinute" :min="1" :max="10000" /></el-form-item
        ><el-form-item label="每分钟写入上限"
          ><el-input-number v-model="form.writePerMinute" :min="1" :max="1000" /></el-form-item
        ><el-form-item label="未完成任务上限"
          ><el-input-number v-model="form.activeLimit" :min="1" :max="50" /></el-form-item></el-form
      ><template #footer
        ><el-button @click="dialog = false">取消</el-button
        ><el-button type="primary" :loading="busy" @click="create"
          >创建并发放密钥</el-button
        ></template
      >
    </el-dialog>
    <el-dialog
      :model-value="!!selected"
      :title="`${selected?.name || ''} · 密钥管理`"
      width="760px"
      @close="selected = null"
      ><el-table :data="keys"
        ><el-table-column prop="prefix" label="密钥前缀" /><el-table-column
          prop="scopes"
          label="权限"
        /><el-table-column prop="expires_at" label="到期时间" /><el-table-column label="状态"
          ><template #default="{ row }"
            >{{ row.revoked ? '已撤销' : '未撤销'
            }}<el-button v-if="!row.revoked" text type="danger" @click="revoke(row)"
              >撤销</el-button
            ></template
          ></el-table-column
        ></el-table
      ><template #footer
        ><el-button type="primary" @click="rotate">轮换密钥</el-button></template
      ></el-dialog
    >
    <el-dialog
      :model-value="!!issued"
      title="请保存新密钥"
      width="640px"
      :close-on-click-modal="false"
      @close="issued = ''"
    >
      <el-alert
        title="完整密钥仅显示这一次。关闭后无法再次查看，请保存到接入系统的密钥配置中。"
        type="warning"
        :closable="false"
      />
      <p>到期：{{ new Date(issuedExpiry).toLocaleString('zh-CN') }}</p>
      <el-input :model-value="issued" readonly /><template #footer
        ><el-button @click="copy">复制密钥</el-button
        ><el-button type="primary" @click="issued = ''">已保存，关闭</el-button></template
      >
    </el-dialog>
  </section>
</template>
