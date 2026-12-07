import type { CsrfTokenResponse } from '../types/Auth'
import { createApiRequestError } from './apiError'

const API_BASE_URL = (import.meta.env.VITE_API_BASE_URL ?? '').replace(
  /\/+$/,
  '',
)
const DEFAULT_CSRF_HEADER_NAME = 'X-XSRF-TOKEN'
const XSRF_COOKIE_NAME = 'XSRF-TOKEN'
const MUTATING_METHODS = new Set(['POST', 'PUT', 'PATCH', 'DELETE'])

type UnauthorizedHandler = () => void

let unauthorizedHandler: UnauthorizedHandler | null = null
let inflightCsrfRequest: Promise<{ headerName: string; token: string }> | null =
  null

export function setUnauthorizedHandler(
  handler: UnauthorizedHandler | null,
): void {
  unauthorizedHandler = handler
}

export function buildApiUrl(path: string): string {
  if (/^https?:\/\//i.test(path)) {
    return path
  }
  const normalizedPath = path.startsWith('/') ? path : `/${path}`
  return `${API_BASE_URL}${normalizedPath}`
}

export function readCookie(name: string): string | null {
  if (typeof document === 'undefined' || !document.cookie) {
    return null
  }
  const cookies = document.cookie.split(';')
  const targetPrefix = `${name}=`
  for (const rawCookie of cookies) {
    const trimmed = rawCookie.trim()
    if (trimmed.startsWith(targetPrefix)) {
      const encodedValue = trimmed.slice(targetPrefix.length)
      try {
        const decoded = decodeURIComponent(encodedValue)
        return decoded || null
      } catch {
        return encodedValue || null
      }
    }
  }
  return null
}

export async function ensureCsrfToken(
  forceRefresh = false,
): Promise<{ headerName: string; token: string }> {
  if (!forceRefresh) {
    const existingCookieToken = readCookie(XSRF_COOKIE_NAME)
    if (existingCookieToken) {
      return {
        headerName: DEFAULT_CSRF_HEADER_NAME,
        token: existingCookieToken,
      }
    }
  }

  if (inflightCsrfRequest && !forceRefresh) {
    return inflightCsrfRequest
  }

  const requestPromise = (async () => {
    const response = await fetch(buildApiUrl('/api/auth/csrf'), {
      method: 'GET',
      credentials: 'include',
    })

    if (!response.ok) {
      throw await createApiRequestError(
        response,
        'Failed to initialize CSRF token',
      )
    }

    const payload = (await response.json()) as CsrfTokenResponse
    const cookieToken = readCookie(XSRF_COOKIE_NAME)
    const token = cookieToken || payload.token
    const headerName = payload.headerName || DEFAULT_CSRF_HEADER_NAME

    if (!token) {
      throw new Error('CSRF token was not returned by the server')
    }

    return { headerName, token }
  })().finally(() => {
    inflightCsrfRequest = null
  })

  inflightCsrfRequest = requestPromise
  return requestPromise
}

export type ApiRequestOptions = {
  method?: 'GET' | 'POST' | 'PUT' | 'PATCH' | 'DELETE'
  body?: unknown
  signal?: AbortSignal
  organizationId?: number | null
  handleUnauthorized?: boolean
  skipCsrf?: boolean
}

export async function apiFetch(
  path: string,
  options: ApiRequestOptions = {},
): Promise<Response> {
  const method = options.method ?? 'GET'
  const headers = new Headers()

  if (options.organizationId !== undefined && options.organizationId !== null) {
    headers.set('X-Organization-Id', String(options.organizationId))
  }

  let body: BodyInit | undefined
  if (options.body !== undefined) {
    headers.set('Content-Type', 'application/json')
    body = JSON.stringify(options.body)
  }

  if (MUTATING_METHODS.has(method) && !options.skipCsrf) {
    const csrf = await ensureCsrfToken(false)
    headers.set(csrf.headerName, csrf.token)
  }

  const response = await fetch(buildApiUrl(path), {
    method,
    credentials: 'include',
    headers,
    body,
    signal: options.signal,
  })

  if (response.status === 401 && options.handleUnauthorized !== false) {
    unauthorizedHandler?.()
  }

  return response
}

export async function apiJson<T>(
  path: string,
  fallbackErrorPrefix: string,
  options: ApiRequestOptions = {},
): Promise<T> {
  const response = await apiFetch(path, options)
  if (!response.ok) {
    throw await createApiRequestError(response, fallbackErrorPrefix)
  }
  return (await response.json()) as T
}

export async function apiVoid(
  path: string,
  fallbackErrorPrefix: string,
  options: ApiRequestOptions = {},
): Promise<void> {
  const response = await apiFetch(path, options)
  if (!response.ok) {
    throw await createApiRequestError(response, fallbackErrorPrefix)
  }
}
