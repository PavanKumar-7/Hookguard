import type { DeliveryAttempt } from '../types/DeliveryAttempt'
import { apiJson } from './apiClient'

export async function fetchDeliveryAttempts(
  organizationId: number,
  eventId: number,
  signal?: AbortSignal,
): Promise<DeliveryAttempt[]> {
  return apiJson<DeliveryAttempt[]>(
    `/api/events/${eventId}/attempts`,
    `Failed to load delivery attempts for event #${eventId}`,
    {
      method: 'GET',
      organizationId,
      signal,
    },
  )
}
