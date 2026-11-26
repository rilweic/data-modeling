import { defineStore } from 'pinia'
import { computed, ref } from 'vue'
import { apiRequest, getAuthToken, setAuthToken } from '../api/http'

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
  const initialized = ref(false)

  const isAuthenticated = computed(() => !!token.value)

  async function login(username: string, password: string) {
    const res = await apiRequest<{ token: string; user: AuthUser }>('/api/v1/auth/login', {
      method: 'POST',
      body: JSON.stringify({ username, password }),
    })
    token.value = res.token
    user.value = res.user
    initialized.value = true
    setAuthToken(res.token)
  }

  async function ensureLoaded() {
    if (!token.value) {
      user.value = null
      initialized.value = true
      return
    }
    if (user.value) return
    try {
      user.value = await apiRequest<AuthUser>('/api/v1/auth/me')
    } catch {
      token.value = null
      user.value = null
      setAuthToken(null)
    } finally {
      initialized.value = true
    }
  }

  async function logout() {
    try {
      if (token.value) {
        await apiRequest<void>('/api/v1/auth/logout', { method: 'POST' })
      }
    } finally {
      token.value = null
      user.value = null
      setAuthToken(null)
    }
  }

  return { token, user, initialized, isAuthenticated, login, ensureLoaded, logout }
})
