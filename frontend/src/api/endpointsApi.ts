import type {
  CreateWebhookEndpointRequest,
  CreateWebhookEndpointResponse,
  WebhookEndpoint,
} from '../types/WebhookEndpoint'
import { apiJson, apiVoid } from './apiClient'

export async function fetchEndpoints(
  organizationId: number,
  includeInactive = false,
  signal?: AbortSignal,
): Promise<WebhookEndpoint[]> {
  const path = includeInactive
    ? '/api/endpoints?includeInactive=true'
    : '/api/endpoints'
  return apiJson<WebhookEndpoint[]>(path, 'Failed to load webhook endpoints', {
    method: 'GET',
    organizationId,
    signal,
  })
}

export async function fetchActiveEndpoints(
  organizationId: number,
  signal?: AbortSignal,
): Promise<WebhookEndpoint[]> {
  return fetchEndpoints(organizationId, false, signal)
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

export async function rotateEndpointSecret(
  organizationId: number,
  endpointId: number,
): Promise<CreateWebhookEndpointResponse> {
  return apiJson<CreateWebhookEndpointResponse>(
    `/api/endpoints/${endpointId}/rotate-secret`,
    'Failed to rotate webhook signing secret',
    {
      method: 'POST',
      organizationId,
    },
  )
}

export async function deactivateWebhookEndpoint(
  organizationId: number,
  endpointId: number,
): Promise<WebhookEndpoint> {
  return apiJson<WebhookEndpoint>(
    `/api/endpoints/${endpointId}/deactivate`,
    'Failed to deactivate webhook endpoint',
    {
      method: 'POST',
      organizationId,
    },
  )
}

export async function reactivateWebhookEndpoint(
  organizationId: number,
  endpointId: number,
): Promise<WebhookEndpoint> {
  return apiJson<WebhookEndpoint>(
    `/api/endpoints/${endpointId}/reactivate`,
    'Failed to reactivate webhook endpoint',
    {
      method: 'POST',
      organizationId,
    },
  )
}

export async function deleteWebhookEndpoint(
  organizationId: number,
  endpointId: number,
): Promise<void> {
  return apiVoid(
    `/api/endpoints/${endpointId}`,
    'Failed to delete webhook endpoint',
    {
      method: 'DELETE',
      organizationId,
    },
  )
}
