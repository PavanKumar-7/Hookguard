import type { DeliveryAttemptResult } from '../types/DeliveryAttempt'
import type {
  EventsQueryParams,
  PagedResponse,
  WebhookEventDetail,
  WebhookEventSummary,
} from '../types/WebhookEvent'
import { apiJson } from './apiClient'

export async function fetchEvents(
  organizationId: number,
  params: EventsQueryParams = {},
  signal?: AbortSignal,
): Promise<PagedResponse<WebhookEventSummary>> {
  const searchParams = new URLSearchParams()

  if (params.status) {
    searchParams.set('status', params.status)
  }
  if (params.endpointId !== undefined) {
    searchParams.set('endpointId', String(params.endpointId))
  }
  if (params.page !== undefined) {
    searchParams.set('page', String(params.page))
  }
  if (params.size !== undefined) {
    searchParams.set('size', String(params.size))
  }
  if (params.sortDir) {
    searchParams.set('sortDir', params.sortDir)
  }

  const query = searchParams.toString()
  const url = query ? `/api/events?${query}` : '/api/events'

  return apiJson<PagedResponse<WebhookEventSummary>>(
    url,
    'Failed to load webhook events',
    {
      method: 'GET',
      organizationId,
      signal,
    },
  )
}

export async function fetchEventById(
  organizationId: number,
  id: number,
  signal?: AbortSignal,
): Promise<WebhookEventDetail> {
  return apiJson<WebhookEventDetail>(
    `/api/events/${id}`,
    `Failed to load webhook event #${id}`,
    {
      method: 'GET',
      organizationId,
      signal,
    },
  )
}

export async function retryEvent(
  organizationId: number,
  id: number,
): Promise<DeliveryAttemptResult> {
  return apiJson<DeliveryAttemptResult>(
    `/api/events/${id}/retry`,
    `Failed to trigger manual retry for event #${id}`,
    {
      method: 'POST',
      organizationId,
    },
  )
}
