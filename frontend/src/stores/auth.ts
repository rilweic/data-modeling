import { defineStore } from 'pinia'
import { computed, ref } from 'vue'
import {
  apiRequest,
  getActiveWorkspaceId,
  getAuthToken,
  setActiveWorkspaceId,
  setAuthToken,
} from '../api/http'
import type { WorkspaceView } from '../api/governance'

export interface AuthUser {
  id: number
  tenantId: number
  username: string
  displayName: string
  roleCode: string
}

export const useAuthStore = defineStore('auth', () => {
  const token = ref<string | null>(getAuthToken())
  const user = ref<AuthUser | null>(null)
  const workspaces = ref<WorkspaceView[]>([])
  const activeWorkspaceId = ref<number>(getActiveWorkspaceId())
  const initialized = ref(false)

  const isAuthenticated = computed(() => !!token.value)

  async function loadWorkspacesAndSyncRole() {
    try {
      const list = await apiRequest<WorkspaceView[]>('/api/v1/iam/workspaces')
      workspaces.value = list
      if (list.length > 0 && !list.some((w) => w.id === activeWorkspaceId.value)) {
        activeWorkspaceId.value = list[0].id
        setActiveWorkspaceId(list[0].id)
      }
      user.value = await apiRequest<AuthUser>('/api/v1/auth/me')
    } catch {
      // keep existing state if workspaces cannot be loaded
    }
  }

  async function login(username: string, password: string) {
    const res = await apiRequest<{ token: string; user: AuthUser }>('/api/v1/auth/login', {
      method: 'POST',
      body: JSON.stringify({ username, password }),
    })
    token.value = res.token
    user.value = res.user
    initialized.value = true
    setAuthToken(res.token)
    await loadWorkspacesAndSyncRole()
  }

  async function ensureLoaded() {
    if (!token.value) {
      user.value = null
      workspaces.value = []
      initialized.value = true
      return
    }
    if (user.value && workspaces.value.length > 0) return
    try {
      user.value = await apiRequest<AuthUser>('/api/v1/auth/me')
      await loadWorkspacesAndSyncRole()
    } catch {
      token.value = null
      user.value = null
      workspaces.value = []
      setAuthToken(null)
    } finally {
      initialized.value = true
    }
  }

  async function switchWorkspace(workspaceId: number) {
    if (workspaceId === activeWorkspaceId.value) return
    activeWorkspaceId.value = workspaceId
    setActiveWorkspaceId(workspaceId)
    try {
      user.value = await apiRequest<AuthUser>('/api/v1/auth/me')
    } catch {
      // ignore
    }
  }

  async function refreshWorkspaces() {
    if (!token.value) return
    workspaces.value = await apiRequest<WorkspaceView[]>('/api/v1/iam/workspaces')
  }

  async function logout() {
    try {
      if (token.value) {
        await apiRequest<void>('/api/v1/auth/logout', { method: 'POST' })
      }
    } finally {
      token.value = null
      user.value = null
      workspaces.value = []
      setAuthToken(null)
    }
  }

  return {
    token,
    user,
    workspaces,
    activeWorkspaceId,
    initialized,
    isAuthenticated,
    login,
    ensureLoaded,
    switchWorkspace,
    refreshWorkspaces,
    logout,
  }
})
