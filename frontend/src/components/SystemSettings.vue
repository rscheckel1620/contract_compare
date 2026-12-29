<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { api, post } from '../api'
const active = ref('status'),
  error = ref(''),
  busy = ref(false),
  status = ref<any>(null),
  audit = ref<any[]>([]),
  identities = ref<any[]>([])
const callback = ref(''),
  encryptionConfigured = ref(false),
  groupText = ref(''),
  tested = ref(false)
const oidc = ref({
  enabled: false,
  displayName: '统一身份登录',
  issuer: '',
  clientId: '',
  clientSecret: '',
  admission: 'PREAUTHORIZED',
  groupClaim: 'groups',
})
const identity = ref({ subject: '', displayName: '' }),
  retention = ref({ retentionDays: 30, auditDays: 180 })
async function load() {
  error.value = ''
  try {
    const [health, config, settings, events, allowed] = await Promise.all([
      api<any>('/admin/status'),
      api<any>('/admin/oidc'),
      api<any[]>('/admin/retention'),
      api<any[]>('/admin/audit'),
      api<any[]>('/admin/oidc/identities'),
    ])
    status.value = health
    audit.value = events
    identities.value = allowed
    callback.value = config.callback
    encryptionConfigured.value = config.encryptionConfigured
    if (config.issuer) {
      oidc.value = {
        enabled: config.enabled,
        displayName: config.display_name,
        issuer: config.issuer,
        clientId: config.client_id,
        clientSecret: '',
        admission: config.admission,
        groupClaim: config.group_claim,
      }
      groupText.value = config.allowed_groups || ''
    }
    retention.value.retentionDays = Number(
      settings.find((s) => s.name === 'retention_days')?.value || 30,
    )
    retention.value.auditDays = Number(settings.find((s) => s.name === 'audit_days')?.value || 180)
  } catch (e) {
    error.value = e instanceof Error ? e.message : '读取失败'
  }
}
function config() {
  return {
    ...oidc.value,
    allowedGroups: groupText.value
      .split('\n')
      .map((s) => s.trim())
      .filter(Boolean),
  }
}
async function test() {
  busy.value = true
  error.value = ''
  try {
    await post('/admin/oidc/test', config())
    tested.value = true
    ElMessage.success('发现文档可访问；请在保存后验证真实登录与准入规则')
  } catch (e) {
    error.value = e instanceof Error ? e.message : '测试失败'
  } finally {
    busy.value = false
  }
}
async function save() {
  busy.value = true
  error.value = ''
  try {
    await post('/admin/oidc', config())
    oidc.value.clientSecret = ''
    tested.value = false
    ElMessage.success('配置已保存，已有 OIDC 会话将失效')
  } catch (e) {
    error.value = e instanceof Error ? e.message : '保存失败'
  } finally {
    busy.value = false
  }
}
async function authorize() {
  try {
    await post('/admin/oidc/identities', { ...identity.value, issuer: oidc.value.issuer })
    identity.value = { subject: '', displayName: '' }
    identities.value = await api('/admin/oidc/identities')
    ElMessage.success('身份已预授权')
  } catch (e) {
    error.value = e instanceof Error ? e.message : '授权失败'
  }
}
async function saveRetention() {
  try {
    await post('/admin/retention', retention.value)
    ElMessage.success('保留策略已保存；任务保留天数适用于新任务')
  } catch (e) {
    error.value = e instanceof Error ? e.message : '保存失败'
  }
}
onMounted(load)
</script>
<template>
  <section class="users-page">
    <div class="page-heading">
      <div>
        <span class="eyebrow">SYSTEM SETTINGS</span>
        <h1>系统管理</h1>
        <p>查看运行状态，配置统一身份与数据保留策略。</p>
      </div>
      <el-button @click="load">刷新</el-button>
    </div>
    <el-alert v-if="error" :title="error" type="error" :closable="false" />
    <el-tabs v-model="active">
      <el-tab-pane label="运行状态" name="status"
        ><template v-if="status"
          ><div class="health-grid">
            <div v-for="(up, name) in status.dependencies" :key="name" class="health-card">
              <strong>{{ name }}</strong
              ><el-tag :type="up ? 'success' : 'danger'">{{ up ? '可用' : '不可用' }}</el-tag>
            </div>
          </div>
          <p>
            原件占用 {{ (status.storageBytes / 1024 / 1024).toFixed(1) }} MiB · 最长排队
            {{ status.oldestQueueSeconds }} 秒 · 待清理 {{ status.cleanupPending }} 项 · 清理重试
            {{ status.cleanupRetries }} 项
          </p>
          <template v-if="status.processing24h">
            <p class="metric-note">
              近 24 小时有耗时记录的
              {{ status.processing24h.samples }} 个结束任务，以下为均值（毫秒），提取耗时包含
              OCR；重试任务记录最后一次执行。
            </p>
            <el-table :data="[status.processing24h]">
              <el-table-column
                prop="queueMs"
                label="排队"
                :formatter="(_r: any, _c: any, v: any) => Number(v || 0).toFixed(0)"
              />
              <el-table-column
                prop="scanMs"
                label="安全扫描"
                :formatter="(_r: any, _c: any, v: any) => Number(v || 0).toFixed(0)"
              />
              <el-table-column
                prop="extractMs"
                label="文字提取"
                :formatter="(_r: any, _c: any, v: any) => Number(v || 0).toFixed(0)"
              />
              <el-table-column
                prop="ocrMs"
                label="其中 OCR"
                :formatter="(_r: any, _c: any, v: any) => Number(v || 0).toFixed(0)"
              />
              <el-table-column
                prop="compareMs"
                label="差异计算"
                :formatter="(_r: any, _c: any, v: any) => Number(v || 0).toFixed(0)"
              />
            </el-table>
            <p v-if="status.currentApiMemory" class="metric-note">
              当前响应 API 的 JVM 堆
              {{ (status.currentApiMemory.usedBytes / 1048576).toFixed(1) }} /
              {{
                (status.currentApiMemory.maxBytes / 1048576).toFixed(1)
              }}
              MiB；各容器总内存请结合运维监控查看。
            </p>
            <el-table v-if="status.failures24h?.length" :data="status.failures24h"
              ><el-table-column prop="code" label="近 24 小时失败类别" /><el-table-column
                prop="count"
                label="数量"
            /></el-table>
            <el-table :data="status.maintenance"
              ><el-table-column prop="name" label="后台巡检" /><el-table-column
                prop="lastSuccess"
                label="最近完成批次" /><el-table-column prop="failures" label="连续失败"
            /></el-table>
          </template>
          <el-table :data="status.tasks"
            ><el-table-column prop="status" label="任务状态" /><el-table-column
              prop="count"
              label="数量" /></el-table></template
      ></el-tab-pane>
      <el-tab-pane label="统一身份 OIDC" name="oidc"
        ><el-alert
          v-if="!encryptionConfigured"
          title="部署中尚未配置身份密钥加密主密钥，暂不能保存 Client Secret。"
          type="warning"
          :closable="false"
        /><el-form label-position="top" class="configuration-form" @input="tested = false"
          ><el-form-item label="启用统一身份登录"><el-switch v-model="oidc.enabled" /></el-form-item
          ><el-form-item label="登录入口名称"
            ><el-input v-model="oidc.displayName" maxlength="100" /></el-form-item
          ><el-form-item label="Issuer"
            ><el-input
              v-model="oidc.issuer"
              placeholder="https://identity.example.com/realms/company" /></el-form-item
          ><el-form-item label="Client ID"><el-input v-model="oidc.clientId" /></el-form-item
          ><el-form-item label="Client Secret（已保存时可留空以保留原值）"
            ><el-input
              v-model="oidc.clientSecret"
              type="password"
              show-password
              autocomplete="new-password" /></el-form-item
          ><el-form-item label="回调地址"
            ><el-input :model-value="callback" readonly /></el-form-item
          ><el-form-item label="首次登录准入"
            ><el-radio-group v-model="oidc.admission"
              ><el-radio value="PREAUTHORIZED">仅预授权身份</el-radio
              ><el-radio value="GROUPS">组白名单内首次创建</el-radio></el-radio-group
            ></el-form-item
          ><template v-if="oidc.admission === 'GROUPS'"
            ><el-form-item label="组声明名称"><el-input v-model="oidc.groupClaim" /></el-form-item
            ><el-form-item label="允许的组（每行一个，精确匹配）"
              ><el-input v-model="groupText" type="textarea" :rows="3" /></el-form-item></template
          ><el-button :loading="busy" @click="test">测试连接</el-button
          ><el-button
            type="primary"
            :loading="busy"
            :disabled="!tested || !encryptionConfigured"
            @click="save"
            >保存配置</el-button
          ></el-form
        >
        <h3>预授权外部身份</h3>
        <p class="muted">使用身份提供方的 Subject，不按邮箱合并账号。停用账号请到用户管理。</p>
        <el-form inline
          ><el-form-item label="Subject"><el-input v-model="identity.subject" /></el-form-item
          ><el-form-item label="显示名"><el-input v-model="identity.displayName" /></el-form-item
          ><el-button @click="authorize">添加预授权</el-button></el-form
        ><el-table :data="identities"
          ><el-table-column prop="displayName" label="显示名" /><el-table-column
            prop="subject"
            label="Subject" /><el-table-column prop="issuer" label="Issuer"
        /></el-table>
      </el-tab-pane>
      <el-tab-pane label="保留策略" name="retention"
        ><el-alert
          title="任务保留天数只影响新建任务。已下载报告与备份副本需按运维策略独立清理。"
          type="info"
          :closable="false"
        /><el-form label-position="top" class="configuration-form"
          ><el-form-item label="新任务保留天数"
            ><el-input-number
              v-model="retention.retentionDays"
              :min="1"
              :max="3650" /></el-form-item
          ><el-form-item label="审计保留天数（缩短后到期事件会被清理）"
            ><el-input-number v-model="retention.auditDays" :min="1" :max="3650" /></el-form-item
          ><el-button type="primary" @click="saveRetention">保存策略</el-button></el-form
        ></el-tab-pane
      >
      <el-tab-pane label="审计记录" name="audit"
        ><el-table :data="audit"
          ><el-table-column prop="created_at" label="时间" /><el-table-column
            prop="action"
            label="操作" /><el-table-column prop="actor_id" label="操作者 ID" /><el-table-column
            prop="target_id"
            label="目标 ID" /><el-table-column prop="source_ip" label="来源 IP"
        /></el-table>
        <p class="muted">显示最近 100 条，不记录合同正文、密码或完整密钥。</p></el-tab-pane
      >
    </el-tabs>
  </section>
</template>
