import type { WebhookEventStatus } from './WebhookEvent'

export type DeliveryAttempt = {
  id: number
  attemptNumber: number
  httpStatus: number | null
  success: boolean
  responseBodySummary: string | null
  errorMessage: string | null
  durationMs: number
  attemptedAt: string
}

export type DeliveryAttemptResult = {
  attemptId: number
  webhookEventId: number
  attemptNumber: number
  httpStatus: number | null
  success: boolean
  eventStatus: WebhookEventStatus
  nextRetryAt: string | null
  responseBodySummary: string | null
  errorMessage: string | null
  durationMs: number
  attemptedAt: string
}
