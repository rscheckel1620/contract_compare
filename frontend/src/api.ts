let csrf: { token: string; headerName: string } | undefined

export class ApiError extends Error {
  constructor(
    message: string,
    public status: number,
    public code: string,
  ) {
    super(message)
  }
}

export async function refreshCsrf() {
  const response = await fetch('/api/v1/auth/csrf', {
    credentials: 'same-origin',
    cache: 'no-store',
  })
  if (!response.ok) throw new ApiError('服务暂不可用，请稍后重试', response.status, 'UNAVAILABLE')
  csrf = await response.json()
}

export async function api<T>(path: string, options: RequestInit = {}): Promise<T> {
  const headers = new Headers(options.headers)
  const write = options.method && !['GET', 'HEAD'].includes(options.method)
  if (write) {
    if (!csrf) await refreshCsrf()
    headers.set(csrf!.headerName, csrf!.token)
  }
  const response = await fetch(`/api/v1${path}`, {
    ...options,
    headers,
    credentials: 'same-origin',
    cache: 'no-store',
  })
  if (!response.ok) {
    const body = await response.json().catch(() => ({}))
    if (response.status === 401) window.dispatchEvent(new Event('session-expired'))
    throw new ApiError(
      body.message || `请求失败（${response.status}）`,
      response.status,
      body.code || 'REQUEST_FAILED',
    )
  }
  if (response.status === 204) return undefined as T
  return response.json()
}

export function post<T>(path: string, body: unknown, headers: Record<string, string> = {}) {
  return api<T>(path, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', ...headers },
    body: JSON.stringify(body),
  })
}

export async function upload(
  file: File,
  progress: (percent: number) => void,
): Promise<import('./types').UploadedFile> {
  if (!csrf) await refreshCsrf()
  return new Promise((resolve, reject) => {
    const xhr = new XMLHttpRequest()
    xhr.open('POST', '/api/v1/files')
    xhr.setRequestHeader(csrf!.headerName, csrf!.token)
    xhr.upload.onprogress = (event) => {
      if (event.lengthComputable) progress(Math.round((event.loaded / event.total) * 100))
    }
    xhr.onload = () => {
      let body: any
      try {
        body = JSON.parse(xhr.responseText)
      } catch {
        reject(new Error('上传服务返回异常'))
        return
      }
      if (xhr.status >= 200 && xhr.status < 300) resolve(body)
      else {
        if (xhr.status === 401) window.dispatchEvent(new Event('session-expired'))
        reject(new ApiError(body.message || '上传失败', xhr.status, body.code))
      }
    }
    xhr.onerror = () => reject(new Error('网络连接中断，请重新上传'))
    xhr.timeout = 120000
    xhr.ontimeout = () => reject(new Error('上传超时，请重试'))
    const data = new FormData()
    data.append('file', file)
    xhr.send(data)
  })
}
