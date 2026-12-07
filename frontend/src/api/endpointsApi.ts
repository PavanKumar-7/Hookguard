import type {
  CreateWebhookEndpointRequest,
  CreateWebhookEndpointResponse,
  WebhookEndpoint,
} from '../types/WebhookEndpoint'
import { apiJson } from './apiClient'

export async function fetchActiveEndpoints(
  organizationId: number,
  signal?: AbortSignal,
): Promise<WebhookEndpoint[]> {
  return apiJson<WebhookEndpoint[]>(
    '/api/endpoints',
    'Failed to load webhook endpoints',
    {
      method: 'GET',
      organizationId,
      signal,
    },
  )
}

export async function createWebhookEndpoint(
  organizationId: number,
  payload: CreateWebhookEndpointRequest,
): Promise<CreateWebhookEndpointResponse> {
  return apiJson<CreateWebhookEndpointResponse>(
    '/api/endpoints',
    'Failed to create webhook endpoint',
    {
      method: 'POST',
      organizationId,
      body: payload,
    },
  )
}
