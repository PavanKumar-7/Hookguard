import { useEffect, useRef, useState, type ChangeEvent, type MouseEvent } from 'react'
import { Link, useNavigate } from 'react-router-dom'
import { fetchActiveEndpoints } from '../api/endpointsApi'
import { fetchEvents } from '../api/eventsApi'
import { EmptyOrganizationPanel } from '../components/EmptyOrganizationPanel'
import { EventStatusBadge } from '../components/EventStatusBadge'
import { useOrganization } from '../hooks/useOrganization'
import type { WebhookEndpoint } from '../types/WebhookEndpoint'
import {
  WEBHOOK_EVENT_STATUSES,
  type PagedResponse,
  type WebhookEventStatus,
  type WebhookEventSummary,
} from '../types/WebhookEvent'
import { formatTimestamp } from '../utils/dateFormat'

const DEFAULT_PAGE_SIZE = 20

export function EventsPage() {
  const navigate = useNavigate()
  const { activeOrganizationId } = useOrganization()
  const activeOrgIdRef = useRef<number | null>(activeOrganizationId)

  const [eventsState, setEventsState] = useState<{
    orgId: number
    data: PagedResponse<WebhookEventSummary> | null
    error: string | null
  } | null>(null)
  const [endpointsState, setEndpointsState] = useState<{
    orgId: number
    items: WebhookEndpoint[]
    error: string | null
  } | null>(null)
  const [statusFilter, setStatusFilter] = useState<WebhookEventStatus | ''>('')
  const [endpointIdFilter, setEndpointIdFilter] = useState<string>('')
  const [sortDir, setSortDir] = useState<'desc' | 'asc'>('desc')
  const [page, setPage] = useState(0)
  const [loadedKey, setLoadedKey] = useState<string | null>(null)
  const [reloadToken, setReloadToken] = useState(0)

  const requestKey =
    activeOrganizationId !== null
      ? `${activeOrganizationId}:${statusFilter}:${endpointIdFilter}:${sortDir}:${page}:${reloadToken}`
      : null

  useEffect(() => {
    activeOrgIdRef.current = activeOrganizationId
  }, [activeOrganizationId])

  useEffect(() => {
    if (activeOrganizationId === null) {
      return
    }

    const requestOrgId = activeOrganizationId
    const controller = new AbortController()

    async function loadEndpoints() {
      try {
        const data = await fetchActiveEndpoints(requestOrgId, controller.signal)
        if (
          controller.signal.aborted ||
          activeOrgIdRef.current !== requestOrgId
        ) {
          return
        }
        setEndpointsState({ orgId: requestOrgId, items: data, error: null })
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
            : 'Unable to load endpoints for filtering.'
        setEndpointsState({ orgId: requestOrgId, items: [], error: message })
      }
    }

    void loadEndpoints()

    return () => {
      controller.abort()
    }
  }, [activeOrganizationId, reloadToken])

  useEffect(() => {
    if (activeOrganizationId === null || requestKey === null) {
      return
    }

    const requestOrgId = activeOrganizationId
    const keyForRequest = requestKey
    const controller = new AbortController()

    async function loadEvents() {
      try {
        const parsedEndpointId = endpointIdFilter
          ? Number(endpointIdFilter)
          : undefined
        const data = await fetchEvents(
          requestOrgId,
          {
            status: statusFilter || undefined,
            endpointId: parsedEndpointId,
            page,
            size: DEFAULT_PAGE_SIZE,
            sortDir,
          },
          controller.signal,
        )
        if (
          controller.signal.aborted ||
          activeOrgIdRef.current !== requestOrgId
        ) {
          return
        }
        setEventsState({ orgId: requestOrgId, data, error: null })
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
            : 'Unable to fetch webhook events from the server.'
        setEventsState({ orgId: requestOrgId, data: null, error: message })
      } finally {
        if (
          !controller.signal.aborted &&
          activeOrgIdRef.current === requestOrgId
        ) {
          setLoadedKey(keyForRequest)
        }
      }
    }

    void loadEvents()

    return () => {
      controller.abort()
    }
  }, [
    activeOrganizationId,
    requestKey,
    statusFilter,
    endpointIdFilter,
    sortDir,
    page,
  ])

  if (activeOrganizationId === null) {
    return <EmptyOrganizationPanel />
  }

  const loading = loadedKey !== requestKey
  const currentEventsResult =
    eventsState && eventsState.orgId === activeOrganizationId ? eventsState : null
  const currentEndpointsResult =
    endpointsState && endpointsState.orgId === activeOrganizationId
      ? endpointsState
      : null
  const pagedData = currentEventsResult?.data ?? null
  const error = currentEventsResult?.error ?? null
  const endpoints = currentEndpointsResult?.items ?? []
  const endpointsError = currentEndpointsResult?.error ?? null

  function handleStatusChange(event: ChangeEvent<HTMLSelectElement>) {
    setStatusFilter(event.target.value as WebhookEventStatus | '')
    setPage(0)
  }

  function handleEndpointChange(event: ChangeEvent<HTMLSelectElement>) {
    setEndpointIdFilter(event.target.value)
    setPage(0)
  }

  function handleSortDirChange(event: ChangeEvent<HTMLSelectElement>) {
    setSortDir(event.target.value as 'desc' | 'asc')
    setPage(0)
  }

  function handleClearFilters() {
    setStatusFilter('')
    setEndpointIdFilter('')
    setSortDir('desc')
    setPage(0)
  }

  function handleRefresh() {
    setReloadToken((count) => count + 1)
  }

  function handlePreviousPage() {
    if (loading || !pagedData || pagedData.first) {
      return
    }
    setPage((current) => Math.max(0, current - 1))
  }

  function handleNextPage() {
    if (loading || !pagedData || pagedData.last) {
      return
    }
    setPage((current) => current + 1)
  }

  function handleRowClick(
    event: MouseEvent<HTMLTableRowElement>,
    eventDbId: number,
  ) {
    if ((event.target as HTMLElement).closest('a, button')) {
      return
    }
    if (window.getSelection()?.toString()) {
      return
    }
    navigate(`/events/${eventDbId}`)
  }

  const hasActiveFilters =
    statusFilter !== '' || endpointIdFilter !== '' || sortDir !== 'desc'
  const events = pagedData?.content ?? []

  return (
    <div className="events-page">
      <div className="events-toolbar">
        <div className="events-filters">
          <div className="filter-group">
            <label className="filter-label" htmlFor="events-status-filter">
              Status
            </label>
            <select
              id="events-status-filter"
              className="form-select"
              value={statusFilter}
              onChange={handleStatusChange}
            >
              <option value="">All Statuses</option>
              {WEBHOOK_EVENT_STATUSES.map((status) => (
                <option key={status} value={status}>
                  {status}
                </option>
              ))}
            </select>
          </div>

          <div className="filter-group">
            <label className="filter-label" htmlFor="events-endpoint-filter">
              Endpoint
            </label>
            <select
              id="events-endpoint-filter"
              className="form-select"
              value={endpointIdFilter}
              onChange={handleEndpointChange}
              disabled={endpointsError !== null && endpoints.length === 0}
            >
              <option value="">All Endpoints</option>
              {endpoints.map((endpoint) => (
                <option key={endpoint.id} value={String(endpoint.id)}>
                  {endpoint.name} (#{endpoint.id})
                </option>
              ))}
            </select>
          </div>

          <div className="filter-group">
            <label className="filter-label" htmlFor="events-sort-filter">
              Received Order
            </label>
            <select
              id="events-sort-filter"
              className="form-select"
              value={sortDir}
              onChange={handleSortDirChange}
            >
              <option value="desc">Newest First</option>
              <option value="asc">Oldest First</option>
            </select>
          </div>
        </div>

        <div className="page-toolbar__actions">
          {hasActiveFilters && (
            <button
              type="button"
              className="btn btn--ghost"
              onClick={handleClearFilters}
              disabled={loading}
            >
              Clear Filters
            </button>
          )}
          <button
            type="button"
            className="btn btn--secondary"
            onClick={handleRefresh}
            disabled={loading}
          >
            {loading ? 'Refreshing...' : 'Refresh'}
          </button>
        </div>
      </div>

      {endpointsError && (
        <p className="filter-warning" role="status">
          Endpoint filter options unavailable: {endpointsError}
        </p>
      )}

      {loading && pagedData === null && (
        <section className="status-panel" aria-live="polite">
          <p className="status-panel__text">Loading webhook events...</p>
        </section>
      )}

      {!loading && error !== null && (
        <section className="status-panel status-panel--error" role="alert">
          <h2 className="status-panel__heading">Unable to load webhook events</h2>
          <p className="status-panel__text">{error}</p>
        </section>
      )}

      {!loading && error === null && pagedData !== null && events.length === 0 && (
        <section className="status-panel empty-state">
          <h2 className="empty-state__title">
            {hasActiveFilters
              ? 'No webhook events match the selected filters'
              : 'No webhook events recorded yet'}
          </h2>
          <p className="status-panel__text">
            {hasActiveFilters
              ? 'Try clearing or adjusting your status or endpoint filter.'
              : 'Incoming signed events accepted by HookGuard will appear here.'}
          </p>
        </section>
      )}

      {error === null && pagedData !== null && events.length > 0 && (
        <section className="table-card" aria-label="Webhook events">
          <div className="table-scroll">
            <table className="data-table">
              <thead>
                <tr>
                  <th>Event ID</th>
                  <th>Event Type</th>
                  <th>Endpoint</th>
                  <th>Status</th>
                  <th>Attempts</th>
                  <th>Received</th>
                  <th>Next Retry</th>
                </tr>
              </thead>
              <tbody>
                {events.map((eventItem) => (
                  <tr
                    key={eventItem.id}
                    className="data-table__row--clickable"
                    onClick={(event) => handleRowClick(event, eventItem.id)}
                  >
                    <td>
                      <div className="event-id-cell">
                        <Link
                          to={`/events/${eventItem.id}`}
                          className="event-row-link mono-wrap"
                          aria-label={`View details for event ${eventItem.eventId}`}
                        >
                          {eventItem.eventId}
                        </Link>
                        <span className="event-id-cell__db">
                          #{eventItem.id}
                        </span>
                      </div>
                    </td>
                    <td className="data-table__url mono-wrap">
                      {eventItem.eventType}
                    </td>
                    <td>
                      <span className="data-table__name">
                        {eventItem.endpointName}
                      </span>
                    </td>
                    <td>
                      <EventStatusBadge status={eventItem.status} />
                    </td>
                    <td className="data-table__id">
                      {eventItem.attemptCount} / {eventItem.maxAttempts}
                    </td>
                    <td className="data-table__timestamp">
                      {formatTimestamp(eventItem.receivedAt)}
                    </td>
                    <td className="data-table__timestamp">
                      {formatTimestamp(eventItem.nextRetryAt)}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>

          <div className="pagination-bar">
            <p className="pagination-bar__info">
              {loading
                ? 'Updating events...'
                : `Page ${pagedData.page + 1} of ${Math.max(1, pagedData.totalPages)} · ${pagedData.totalElements} ${pagedData.totalElements === 1 ? 'event' : 'events'}`}
            </p>
            <div className="pagination-bar__actions">
              <button
                type="button"
                className="btn btn--secondary"
                onClick={handlePreviousPage}
                disabled={loading || pagedData.first}
              >
                Previous
              </button>
              <button
                type="button"
                className="btn btn--secondary"
                onClick={handleNextPage}
                disabled={loading || pagedData.last}
              >
                Next
              </button>
            </div>
          </div>
        </section>
      )}
    </div>
  )
}
