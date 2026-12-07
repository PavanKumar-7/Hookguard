import type { WebhookEndpoint } from './WebhookEndpoint'

export const WEBHOOK_EVENT_STATUSES = [
  'PENDING',
  'PROCESSING',
  'RETRYING',
  'DELIVERED',
  'DEAD_LETTER',
] as const

export type WebhookEventStatus = (typeof WEBHOOK_EVENT_STATUSES)[number]

export type WebhookEventSummary = {
  id: number
  eventId: string
  eventType: string
  status: WebhookEventStatus
  attemptCount: number
  maxAttempts: number
  receivedAt: string
  nextRetryAt: string | null
  endpointId: number
  endpointName: string
}

export type WebhookEventDetail = {
  id: number
  eventId: string
  eventType: string
  payload: string
  status: WebhookEventStatus
  attemptCount: number
  maxAttempts: number
  manualRetryUsed: boolean
  receivedAt: string
  nextRetryAt: string | null
  endpoint: WebhookEndpoint | null
}

export type PagedResponse<T> = {
  content: T[]
  page: number
  size: number
  totalElements: number
  totalPages: number
  first: boolean
  last: boolean
}

export type EventsQueryParams = {
  status?: WebhookEventStatus
  endpointId?: number
  page?: number
  size?: number
  sortDir?: 'asc' | 'desc'
}
