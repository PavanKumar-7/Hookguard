import { useEffect, useRef, useState } from 'react'
import { fetchDashboardStats } from '../api/dashboardApi'
import { useOrganization } from '../hooks/useOrganization'
import type { DashboardStats as DashboardStatsData } from '../types/DashboardStats'
import { EmptyOrganizationPanel } from './EmptyOrganizationPanel'
import { StatsCard } from './StatsCard'

export function DashboardStats() {
  const { activeOrganizationId } = useOrganization()
  const activeOrgIdRef = useRef<number | null>(activeOrganizationId)

  const [statsState, setStatsState] = useState<{
    orgId: number
    data: DashboardStatsData | null
    error: string | null
  } | null>(null)

  useEffect(() => {
    activeOrgIdRef.current = activeOrganizationId
  }, [activeOrganizationId])

  useEffect(() => {
    if (activeOrganizationId === null) {
      return
    }

    const requestOrgId = activeOrganizationId
    const controller = new AbortController()

    async function loadDashboardStats() {
      try {
        const data = await fetchDashboardStats(requestOrgId, controller.signal)
        if (
          controller.signal.aborted ||
          activeOrgIdRef.current !== requestOrgId
        ) {
          return
        }
        setStatsState({ orgId: requestOrgId, data, error: null })
      } catch (err) {
        if (
          controller.signal.aborted ||
          activeOrgIdRef.current !== requestOrgId
        ) {
          return
        }
        const message =
          err instanceof Error
            ? err.message
            : 'Unable to fetch dashboard statistics from the server.'
        setStatsState({ orgId: requestOrgId, data: null, error: message })
      }
    }

    void loadDashboardStats()

    return () => {
      controller.abort()
    }
  }, [activeOrganizationId])

  if (activeOrganizationId === null) {
    return <EmptyOrganizationPanel />
  }

  const currentResult =
    statsState && statsState.orgId === activeOrganizationId ? statsState : null
  const loading = currentResult === null
  const stats = currentResult?.data ?? null
  const error = currentResult?.error ?? null

  if (loading) {
    return (
      <section className="status-panel" aria-live="polite">
        <p className="status-panel__text">Loading dashboard statistics...</p>
      </section>
    )
  }

  if (error !== null || stats === null) {
    return (
      <section className="status-panel status-panel--error" role="alert">
        <h2 className="status-panel__heading">Unable to load dashboard statistics</h2>
        <p className="status-panel__text">
          {error ?? 'No statistics were returned by the backend.'}
        </p>
      </section>
    )
  }

  const eventCards = [
    { title: 'Total Events', value: stats.totalEvents },
    { title: 'Pending', value: stats.pendingEvents },
    { title: 'Processing', value: stats.processingEvents },
    { title: 'Retrying', value: stats.retryingEvents },
    { title: 'Delivered', value: stats.deliveredEvents },
    { title: 'Dead Letter', value: stats.deadLetterEvents },
  ]

  const attemptCards = [
    { title: 'Total Attempts', value: stats.totalAttempts },
    { title: 'Successful Attempts', value: stats.successfulAttempts },
    { title: 'Failed Attempts', value: stats.failedAttempts },
  ]

  return (
    <div className="dashboard-sections">
      <section aria-labelledby="events-overview-heading">
        <h2 id="events-overview-heading" className="section-heading">
          Event Status Overview
        </h2>
        <div className="stats-grid stats-grid--three">
          {eventCards.map((card) => (
            <StatsCard key={card.title} title={card.title} value={card.value} />
          ))}
        </div>
      </section>

      <section aria-labelledby="attempts-overview-heading">
        <h2 id="attempts-overview-heading" className="section-heading">
          Delivery Attempts Overview
        </h2>
        <div className="stats-grid stats-grid--three">
          {attemptCards.map((card) => (
            <StatsCard key={card.title} title={card.title} value={card.value} />
          ))}
        </div>
      </section>
    </div>
  )
}
