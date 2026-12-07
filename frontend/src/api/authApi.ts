import type {
  AuthUser,
  CsrfTokenResponse,
  LoginRequest,
  RegisterRequest,
} from '../types/Auth'
import { apiFetch, apiJson, apiVoid, ensureCsrfToken } from './apiClient'
import { createApiRequestError } from './apiError'

export async function initializeCsrf(): Promise<CsrfTokenResponse> {
  const response = await apiFetch('/api/auth/csrf', {
    method: 'GET',
    handleUnauthorized: false,
  })
  if (!response.ok) {
    throw await createApiRequestError(
      response,
      'Failed to initialize CSRF token',
    )
  }
  return (await response.json()) as CsrfTokenResponse
}

export async function fetchCurrentUser(
  signal?: AbortSignal,
): Promise<AuthUser | null> {
  const response = await apiFetch('/api/auth/me', {
    method: 'GET',
    signal,
    handleUnauthorized: false,
  })

  if (response.status === 401) {
    return null
  }

  if (!response.ok) {
    throw await createApiRequestError(
      response,
      'Failed to verify current user session',
    )
  }

  return (await response.json()) as AuthUser
}

export async function login(payload: LoginRequest): Promise<AuthUser> {
  const user = await apiJson<AuthUser>('/api/auth/login', 'Sign in failed', {
    method: 'POST',
    body: payload,
    handleUnauthorized: false,
  })
  return user
}

export async function register(payload: RegisterRequest): Promise<AuthUser> {
  return apiJson<AuthUser>('/api/auth/register', 'Registration failed', {
    method: 'POST',
    body: payload,
    handleUnauthorized: false,
  })
}

export async function logout(): Promise<void> {
  try {
    await apiVoid('/api/auth/logout', 'Sign out failed', {
      method: 'POST',
      handleUnauthorized: false,
    })
  } finally {
    await ensureCsrfToken(true).catch(() => undefined)
  }
}
