const TOKEN_KEY = 'dm_auth_token'
const WORKSPACE_KEY = 'dm_workspace_id'

export function getAuthToken(): string | null {
  try {
    return localStorage.getItem(TOKEN_KEY)
  } catch {
    return null
  }
}

export function setAuthToken(token: string | null) {
  try {
    if (token) localStorage.setItem(TOKEN_KEY, token)
    else localStorage.removeItem(TOKEN_KEY)
  } catch {
    // ignore
  }
}

export function getActiveWorkspaceId(): number {
  try {
    const raw = localStorage.getItem(WORKSPACE_KEY)
    const parsed = raw ? Number(raw) : NaN
    return Number.isInteger(parsed) && parsed > 0 ? parsed : 1
  } catch {
    return 1
  }
}

export function setActiveWorkspaceId(workspaceId: number) {
  try {
    localStorage.setItem(WORKSPACE_KEY, String(workspaceId))
  } catch {
    // ignore
  }
}

export async function apiRequest<T>(url: string, options?: RequestInit): Promise<T> {
  const token = getAuthToken()
  const headers: Record<string, string> = {
    'Content-Type': 'application/json',
    'X-Workspace-Id': String(getActiveWorkspaceId()),
    ...((options?.headers as Record<string, string>) || {}),
  }
  if (token) {
    headers['Authorization'] = `Bearer ${token}`
  }

  const res = await fetch(url, { ...options, headers })

  if (res.status === 401) {
    setAuthToken(null)
    if (window.location.pathname !== '/login') {
      const redirect = encodeURIComponent(window.location.pathname + window.location.search)
      window.location.href = `/login?redirect=${redirect}`
    }
    const body = await res.json().catch(() => ({}))
    throw new Error(body.message || '请先登录')
  }

  if (!res.ok) {
    const body = await res.json().catch(() => ({}))
    throw new Error(body.message || `HTTP ${res.status}`)
  }

  if (res.status === 204 || res.headers.get('content-length') === '0') {
    return undefined as T
  }
  const text = await res.text()
  return text ? (JSON.parse(text) as T) : (undefined as T)
}

export async function apiUpload<T>(url: string, formData: FormData): Promise<T> {
  const token = getAuthToken()
  const headers: Record<string, string> = {
    'X-Workspace-Id': String(getActiveWorkspaceId()),
  }
  if (token) {
    headers['Authorization'] = `Bearer ${token}`
  }

  const res = await fetch(url, { method: 'POST', body: formData, headers })

  if (res.status === 401) {
    setAuthToken(null)
    if (window.location.pathname !== '/login') {
      const redirect = encodeURIComponent(window.location.pathname + window.location.search)
      window.location.href = `/login?redirect=${redirect}`
    }
    const body = await res.json().catch(() => ({}))
    throw new Error(body.message || '请先登录')
  }

  if (!res.ok) {
    const body = await res.json().catch(() => ({}))
    throw new Error(body.message || `HTTP ${res.status}`)
  }

  const text = await res.text()
  return text ? (JSON.parse(text) as T) : (undefined as T)
}

export async function apiDownload(url: string, fallbackFilename: string): Promise<void> {
  const token = getAuthToken()
  const headers: Record<string, string> = {
    'X-Workspace-Id': String(getActiveWorkspaceId()),
  }
  if (token) {
    headers['Authorization'] = `Bearer ${token}`
  }

  const res = await fetch(url, { method: 'GET', headers })
  if (res.status === 401) {
    setAuthToken(null)
    if (window.location.pathname !== '/login') {
      const redirect = encodeURIComponent(window.location.pathname + window.location.search)
      window.location.href = `/login?redirect=${redirect}`
    }
    throw new Error('请先登录')
  }
  if (!res.ok) {
    const body = await res.json().catch(() => ({}))
    throw new Error(body.message || `HTTP ${res.status}`)
  }

  const blob = await res.blob()
  const disposition = res.headers.get('content-disposition') || ''
  const utf8Match = disposition.match(/filename\*=UTF-8''([^;\n]+)/i)
  const plainMatch = disposition.match(/filename="?([^";\n]+)"?/i)
  const filename = utf8Match
    ? decodeURIComponent(utf8Match[1])
    : plainMatch
      ? plainMatch[1]
      : fallbackFilename

  const objectUrl = URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = objectUrl
  a.download = filename
  document.body.appendChild(a)
  a.click()
  a.remove()
  URL.revokeObjectURL(objectUrl)
}
