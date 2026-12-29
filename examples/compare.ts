/** Node.js >= 22.12: node --experimental-strip-types examples/compare.ts left.docx right.pdf */
import { readFile, writeFile } from 'node:fs/promises'
import { basename } from 'node:path'
import { randomUUID } from 'node:crypto'

const base = (process.env.CONTRACT_BASE_URL || 'http://localhost:18120').replace(/\/$/, '') + '/api/v1'
const key = process.env.CONTRACT_API_KEY
const [left, right] = process.argv.slice(2)
if (!key || !left || !right) throw new Error('Set CONTRACT_API_KEY and provide two file paths.')

async function request<T>(path: string, init: RequestInit = {}): Promise<T> {
  const response = await fetch(base + path, {
    ...init,
    headers: { Authorization: `Bearer ${key}`, ...init.headers },
    signal: AbortSignal.timeout(120_000),
  })
  if (!response.ok) throw new Error(`HTTP ${response.status}: ${await response.text()}`)
  return response.json() as Promise<T>
}
async function upload(path: string) {
  const form = new FormData()
  form.append('file', new Blob([new Uint8Array(await readFile(path))]), basename(path))
  return request<{ id: string }>('/files', { method: 'POST', body: form })
}
const a = await upload(left), b = await upload(right)
const idempotencyKey = randomUUID() // Persist with the business operation; reuse on uncertain retries.
const payload: Record<string, unknown> = {
  leftFileId: a.id,
  rightFileId: b.id,
  mode: 'CONTENT',
  name: '集成示例',
  // Optional opt-in ignore flags (all default to false / empty):
  // ignoreHeadersFooters: true,
  // ignoreFootnotes: false,
  // ignoreFullHalfWidth: false,
  // ignorePunctuation: false,
  // ignoreCase: false,
  // ignorePatterns: '内部机密\n/打印时间[:：]\\s*\\d{4}-\\d{2}-\\d{2}/',
}
if (process.env.CONTRACT_IGNORE_HEADERS_FOOTERS === 'true') {
  payload.ignoreHeadersFooters = true
}
const body = JSON.stringify(payload)
type Task = { id: string; status: string; errorCode?: string; errorMessage?: string }
let task = await request<Task>('/comparisons', {
  method: 'POST', headers: { 'Content-Type': 'application/json', 'Idempotency-Key': idempotencyKey }, body,
})
const deadline = Date.now() + 25 * 60_000
while (['QUEUED', 'RUNNING', 'CANCEL_REQUESTED'].includes(task.status)) {
  if (Date.now() > deadline) throw new Error(`Polling timed out; task ${task.id} remains queryable.`)
  await new Promise(resolve => setTimeout(resolve, 5000))
  task = await request<Task>(`/comparisons/${task.id}`)
}
if (task.status !== 'SUCCEEDED') throw new Error(`${task.status}: ${task.errorCode} ${task.errorMessage}`)
type Page = { rows: unknown[]; nextCursor: string | null; totalRows: number }
let cursor: string | null = null
const rows: unknown[] = []
do {
  const page: Page = await request(`/comparisons/${task.id}/result?limit=1000${cursor ? `&cursor=${encodeURIComponent(cursor)}` : ''}`)
  rows.push(...page.rows); cursor = page.nextCursor
} while (cursor)
await writeFile(`comparison-${task.id}.json`, JSON.stringify({ task, rows }, null, 2))
console.log(`Completed ${task.id}: ${rows.length} aligned rows saved locally.`)
