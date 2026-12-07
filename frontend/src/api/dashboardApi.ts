import type { DashboardStats } from '../types/DashboardStats'
import { apiJson } from './apiClient'

export async function fetchDashboardStats(
  organizationId: number,
  signal?: AbortSignal,
): Promise<DashboardStats> {
  return apiJson<DashboardStats>(
    '/api/dashboard/stats',
    'Failed to load dashboard statistics',
    {
      method: 'GET',
      organizationId,
      signal,
    },
  )
}
