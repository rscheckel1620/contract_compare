export type ReviewStatus = 'pending' | 'confirmed' | 'flagged'

export interface RowReview {
  status: ReviewStatus
  note: string
  updatedAt: string
}

export type TaskReviewMap = Record<number, RowReview>

const KEY_PREFIX = 'cc:review:v1:'

export function loadTaskReviews(taskId: string): TaskReviewMap {
  try {
    const raw = localStorage.getItem(KEY_PREFIX + taskId)
    if (!raw) return {}
    const parsed = JSON.parse(raw)
    return parsed && typeof parsed === 'object' ? parsed : {}
  } catch {
    return {}
  }
}

export function saveTaskReviews(taskId: string, map: TaskReviewMap) {
  try {
    const entries = Object.entries(map).filter(
      ([, v]) => v && (v.status !== 'pending' || v.note.trim().length > 0),
    )
    if (!entries.length) {
      localStorage.removeItem(KEY_PREFIX + taskId)
    } else {
      localStorage.setItem(KEY_PREFIX + taskId, JSON.stringify(Object.fromEntries(entries)))
    }
  } catch {
    // Ignore storage quota / private-mode restrictions.
  }
}

export function summarizeReviews(changeRowIds: number[], map: TaskReviewMap) {
  let confirmed = 0
  let flagged = 0
  for (const id of changeRowIds) {
    const status = map[id]?.status
    if (status === 'confirmed') confirmed++
    else if (status === 'flagged') flagged++
  }
  return {
    total: changeRowIds.length,
    confirmed,
    flagged,
    pending: Math.max(0, changeRowIds.length - confirmed - flagged),
  }
}
