export interface User {
  id: string
  username: string
  displayName: string
  role: 'ADMIN' | 'USER'
  enabled: boolean
  mustChangePassword: boolean
  authSource?: 'LOCAL' | 'OIDC'
}
export interface UploadedFile {
  id: string
  filename: string
  format: string
  sizeBytes: number
  sha256: string
}
export type TaskStatus =
  'QUEUED' | 'RUNNING' | 'CANCEL_REQUESTED' | 'CANCELED' | 'SUCCEEDED' | 'FAILED'
export interface Task {
  id: string
  name: string
  status: TaskStatus
  stage: string
  mode: string
  leftFilename: string
  rightFilename: string
  createdAt: string
  completedAt: string | null
  inserted: number
  deleted: number
  replaced: number
  errorCode: string | null
  errorMessage: string | null
  attempt: number
  leftFileId: string
  rightFileId: string
  leftFormat: string
  rightFormat: string
  expiresAt: string
  lifecycle: string
  leftSha256: string
  rightSha256: string
  configuration: Record<string, string>
}
export interface CompareOptionPayload {
  ignoreHeadersFooters: boolean
  ignoreFootnotes: boolean
  ignoreFullHalfWidth: boolean
  ignorePunctuation: boolean
  ignoreCase: boolean
  ignorePatterns: string
}
export interface Span {
  kind: 'EQUAL' | 'INSERT' | 'DELETE'
  start: number
  end: number
  text: string
}
export interface Source {
  page: number
  location: string
  method: string
  confidence: number | null
  polygon: number[][] | null
}
export interface Side {
  line: number
  text: string
  spans: Span[]
  originalText?: string
  originalOffsets?: number[]
  source?: Source | null
  sourceRanges?: { start: number; end: number; source: Source }[]
  blockId?: string
}
export interface Row {
  id: number
  type: 'EQUAL' | 'INSERT' | 'DELETE' | 'REPLACE'
  left: Side | null
  right: Side | null
}
export interface Result {
  engineVersion: string
  mode: string
  summary: { inserted: number; deleted: number; replaced: number; total: number }
  warnings: string[]
  rows: Row[]
  nextCursor?: string | null
  totalRows?: number
  leftParser?: string
  rightParser?: string
  leftModelHashes?: Record<string, string>
  rightModelHashes?: Record<string, string>
  ocrConfidenceThreshold?: number | null
  layoutItems?: { side: 'left' | 'right'; text: string; source: Source; reason: string }[] | null
}
