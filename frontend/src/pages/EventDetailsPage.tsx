import { useEffect, useRef, useState } from 'react'
import { Link, useParams } from 'react-router-dom'
import { ApiRequestError } from '../api/apiError'
import { fetchEventById, retryEvent } from '../api/eventsApi'
import { DeliveryAttemptsTimeline } from '../components/DeliveryAttemptsTimeline'
import { EmptyOrganizationPanel } from '../components/EmptyOrganizationPanel'
import { EventStatusBadge } from '../components/EventStatusBadge'
import { ManualRetryModal } from '../components/ManualRetryModal'
import { useOrganization } from '../hooks/useOrganization'
import type { OrganizationRole } from '../types/Auth'
import type { WebhookEventDetail } from '../types/WebhookEvent'
import { formatTimestamp } from '../utils/dateFormat'

type RetryNotification = {
  eventId: number
  tone: 'success' | 'warning' | 'error'
  title: string
  message: string
}

function formatJsonPayload(rawPayload: string): string {
  try {
    const parsed: unknown = JSON.parse(rawPayload)
    return JSON.stringify(parsed, null, 2)
  } catch {
    return rawPayload
  }
}

function getRetryUnavailableReason(
  detail: WebhookEventDetail,
  role: OrganizationRole | null,
): string {
  if (role !== 'OWNER' && role !== 'ADMIN') {
    return 'Manual retry requires OWNER or ADMIN permissions in this organization.'
  }
  switch (detail.status) {
    case 'PENDING':
      return 'Manual retry is unavailable while this event is queued for automatic delivery.'
    case 'PROCESSING':
      return 'Manual retry is unavailable while a delivery attempt is currently in progress.'
    case 'RETRYING':
      return 'Manual retry is unavailable while automatic retries are still scheduled.'
    case 'DELIVERED':
      return 'Manual retry is unavailable because this event has already been delivered.'
    case 'DEAD_LETTER':
      return detail.manualRetryUsed
        ? 'Manual retry is unavailable because this event has already used its single manual retry allowance.'
        : ''
  }
}

export function EventDetailsPage() {
  const { id } = useParams<{ id: string }>()
  const isValidId = Boolean(id && /^[1-9]\d*$/.test(id))
  const { activeOrganizationId, activeRole } = useOrganization()
  const activeOrgIdRef = useRef<number | null>(activeOrganizationId)

  const [eventDetail, setEventDetail] = useState<WebhookEventDetail | null>(null)
  const [loadedKey, setLoadedKey] = useState<string | null>(null)
  const [error, setError] = useState<string | null>(null)
  const [errorStatus, setErrorStatus] = useState<number | null>(null)
  const [refreshing, setRefreshing] = useState(false)
  const [reloadToken, setReloadToken] = useState(0)
  const [isRetryModalOpen, setIsRetryModalOpen] = useState(false)
  const [retrying, setRetrying] = useState(false)
  const [retryNotification, setRetryNotification] =
    useState<RetryNotification | null>(null)

  const currentRequestKey =
    activeOrganizationId !== null && id
      ? `${activeOrganizationId}:${id}`
      : null

  useEffect(() => {
    activeOrgIdRef.current = activeOrganizationId
  }, [activeOrganizationId])

  useEffect(() => {
    if (activeOrganizationId === null || !id || !/^[1-9]\d*$/.test(id)) {
      return
    }

    const requestOrgId = activeOrganizationId
    const requestKey = `${requestOrgId}:${id}`
    const controller = new AbortController()
    const eventDbId = Number(id)

    async function loadEventDetail() {
      try {
        const data = await fetchEventById(
          requestOrgId,
          eventDbId,
          controller.signal,
        )
        if (
          controller.signal.aborted ||
          activeOrgIdRef.current !== requestOrgId
        ) {
          return
        }
        setEventDetail(data)
        setError(null)
        setErrorStatus(null)
      } catch (err) {
        if (
          controller.signal.aborted ||
          activeOrgIdRef.current !== requestOrgId
        ) {
          return
        }
        setEventDetail(null)
        if (err instanceof ApiRequestError) {
          setErrorStatus(err.status)
          setError(err.message)
        } else {
          setErrorStatus(null)
          setError(
            err instanceof Error
              ? err.message
              : 'Unable to fetch webhook event details from the server.',
          )
        }
      } finally {
        if (
          !controller.signal.aborted &&
          activeOrgIdRef.current === requestOrgId
        ) {
          setLoadedKey(requestKey)
          setRefreshing(false)
        }
      }
    }

    void loadEventDetail()

    return () => {
      controller.abort()
    }
  }, [activeOrganizationId, id, reloadToken])

  if (activeOrganizationId === null) {
    return <EmptyOrganizationPanel />
  }

  const orgId = activeOrganizationId

  function handleRefresh() {
    if (!isValidId) {
      return
    }
    setRefreshing(true)
    setError(null)
    setErrorStatus(null)
    setReloadToken((count) => count + 1)
  }

  async function handleConfirmManualRetry() {
    if (!currentDetail || !canManualRetry || retrying) {
      return
    }

    setRetrying(true)
    try {
      const result = await retryEvent(orgId, currentDetail.id)
      if (activeOrgIdRef.current !== orgId) {
        return
      }
      setIsRetryModalOpen(false)

      setEventDetail((previous) =>
        previous && previous.id === currentDetail.id
          ? {
              ...previous,
              status: result.eventStatus,
              attemptCount: result.attemptNumber,
              maxAttempts: Math.max(previous.maxAttempts, result.attemptNumber),
              manualRetryUsed: true,
              nextRetryAt: result.nextRetryAt,
            }
          : previous,
      )

      if (result.success) {
        const statusSuffix =
          result.httpStatus !== null ? ` (HTTP ${result.httpStatus})` : ''
        setRetryNotification({
          eventId: currentDetail.id,
          tone: 'success',
          title: 'Manual retry succeeded',
          message: `Attempt #${result.attemptNumber} delivered successfully${statusSuffix} in ${result.durationMs} ms. Event status is now ${result.eventStatus}.`,
        })
      } else {
        const statusSummary =
          result.httpStatus !== null
            ? `HTTP ${result.httpStatus}`
            : 'no HTTP status'
        const reasonSuffix = result.errorMessage
          ? ` — ${result.errorMessage}`
          : ''
        setRetryNotification({
          eventId: currentDetail.id,
          tone: 'warning',
          title: 'Manual retry recorded — destination delivery failed',
          message: `Attempt #${result.attemptNumber} finished with ${statusSummary} in ${result.durationMs} ms${reasonSuffix}. Event remains ${result.eventStatus}.`,
        })
      }

      setRefreshing(true)
      setReloadToken((count) => count + 1)
    } catch (err) {
      if (activeOrgIdRef.current !== orgId) {
        return
      }
      setIsRetryModalOpen(false)
      if (err instanceof ApiRequestError) {
        if (err.status === 403) {
          setRetryNotification({
            eventId: currentDetail.id,
            tone: 'error',
            title: 'Manual retry denied (403)',
            message:
              'Only OWNER or ADMIN members can trigger manual retries.',
          })
        } else if (err.status === 404) {
          setRetryNotification({
            eventId: currentDetail.id,
            tone: 'error',
            title: 'Manual retry unavailable (404)',
            message: err.message,
          })
        } else if (err.status === 409) {
          setRetryNotification({
            eventId: currentDetail.id,
            tone: 'error',
            title: 'Manual retry rejected (409 Conflict)',
            message: err.message,
          })
          setRefreshing(true)
          setReloadToken((count) => count + 1)
        } else {
          setRetryNotification({
            eventId: currentDetail.id,
            tone: 'error',
            title: 'Manual retry failed',
            message: err.message,
          })
        }
      } else {
        setRetryNotification({
          eventId: currentDetail.id,
          tone: 'error',
          title: 'Network error during manual retry',
          message:
            err instanceof Error
              ? err.message
              : 'Unable to reach the server to trigger manual retry.',
        })
      }
    } finally {
      if (activeOrgIdRef.current === orgId) {
        setRetrying(false)
      }
    }
  }

  if (!isValidId) {
    return (
      <div className="event-details-page">
        <div className="page-toolbar">
          <Link to="/events" className="btn btn--secondary btn--link">
            ← Back to Events
          </Link>
        </div>
        <section className="status-panel status-panel--error" role="alert">
          <h2 className="status-panel__heading">Invalid Event ID</h2>
          <p className="status-panel__text">
            Event IDs must be positive integers. Select an event from the events list.
          </p>
        </section>
      </div>
    )
  }

  const isLoading = loadedKey !== currentRequestKey || refreshing
  const currentDetail =
    eventDetail && String(eventDetail.id) === id ? eventDetail : null
  const canManualRetryRole = activeRole === 'OWNER' || activeRole === 'ADMIN'
  const canManualRetry =
    currentDetail !== null &&
    canManualRetryRole &&
    currentDetail.status === 'DEAD_LETTER' &&
    !currentDetail.manualRetryUsed
  const unavailableReason = currentDetail
    ? getRetryUnavailableReason(currentDetail, activeRole)
    : ''
  const visibleNotification =
    retryNotification && retryNotification.eventId === Number(id)
      ? retryNotification
      : null

  return (
    <div className="event-details-page">
      <div className="page-toolbar">
        <Link to="/events" className="btn btn--secondary btn--link">
          ← Back to Events
        </Link>
        <div className="page-toolbar__actions">
          <button
            type="button"
            className="btn btn--secondary"
            onClick={handleRefresh}
            disabled={isLoading || retrying}
          >
            {isLoading ? 'Loading...' : 'Refresh'}
          </button>
          <button
            type="button"
            className="btn btn--primary"
            onClick={() => setIsRetryModalOpen(true)}
            disabled={!canManualRetry || retrying || isLoading}
          >
            {retrying ? 'Retrying...' : 'Manual Retry'}
          </button>
        </div>
      </div>

      {visibleNotification && (
        <div
          className={`notification-banner notification-banner--${visibleNotification.tone}`}
          role={visibleNotification.tone === 'error' ? 'alert' : 'status'}
        >
          <div className="notification-banner__content">
            <strong className="notification-banner__title">
              {visibleNotification.title}
            </strong>
            <p className="notification-banner__message">
              {visibleNotification.message}
            </p>
          </div>
          <button
            type="button"
            className="btn btn--ghost notification-banner__close"
            onClick={() => setRetryNotification(null)}
            aria-label="Dismiss notification"
          >
            Dismiss
          </button>
        </div>
      )}

      {isLoading && currentDetail === null && (
        <section className="status-panel" aria-live="polite">
          <p className="status-panel__text">Loading event details...</p>
        </section>
      )}

      {!isLoading && error !== null && (
        <section className="status-panel status-panel--error" role="alert">
          <h2 className="status-panel__heading">
            {errorStatus === 404
              ? `Webhook event #${id} was not found`
              : 'Unable to load webhook event details'}
          </h2>
          <p className="status-panel__text">{error}</p>
        </section>
      )}

      {currentDetail !== null && (
        <div className="details-stack">
          <section className="detail-card" aria-labelledby="event-summary-heading">
            <div className="detail-card__header">
              <div>
                <h2 id="event-summary-heading" className="detail-card__title">
                  {currentDetail.eventId}
                </h2>
                <p className="detail-card__subtitle">
                  Database ID #{currentDetail.id}
                </p>
              </div>
              <EventStatusBadge status={currentDetail.status} />
            </div>

            <dl className="detail-grid">
              <div className="detail-item">
                <dt>Database Event ID</dt>
                <dd className="tabular-nums">#{currentDetail.id}</dd>
              </div>
              <div className="detail-item">
                <dt>Event ID</dt>
                <dd className="mono-wrap">{currentDetail.eventId}</dd>
              </div>
              <div className="detail-item">
                <dt>Event Type</dt>
                <dd className="mono-wrap">{currentDetail.eventType}</dd>
              </div>
              <div className="detail-item">
                <dt>Delivery Attempts</dt>
                <dd className="tabular-nums">
                  {currentDetail.attemptCount} / {currentDetail.maxAttempts}
                </dd>
              </div>
              <div className="detail-item">
                <dt>Received Timestamp</dt>
                <dd className="tabular-nums">
                  {formatTimestamp(currentDetail.receivedAt)}
                </dd>
              </div>
              <div className="detail-item">
                <dt>Next Retry Timestamp</dt>
                <dd className="tabular-nums">
                  {currentDetail.nextRetryAt
                    ? formatTimestamp(currentDetail.nextRetryAt)
                    : 'Not scheduled'}
                </dd>
              </div>
            </dl>

            <p className="retry-status-note">
              {canManualRetry
                ? 'Eligible for one manual retry attempt.'
                : unavailableReason}
            </p>
          </section>

          {currentDetail.endpoint && (
            <section className="detail-card" aria-labelledby="endpoint-meta-heading">
              <div className="detail-card__header">
                <h2 id="endpoint-meta-heading" className="detail-card__section-title">
                  Destination Endpoint
                </h2>
                <span className="status-badge status-badge--active">
                  {currentDetail.endpoint.active ? 'Active' : 'Inactive'}
                </span>
              </div>

              <dl className="detail-grid detail-grid--two">
                <div className="detail-item">
                  <dt>Endpoint Name</dt>
                  <dd>
                    {currentDetail.endpoint.name} (#{currentDetail.endpoint.id})
                  </dd>
                </div>
                <div className="detail-item">
                  <dt>Destination URL</dt>
                  <dd className="mono-wrap detail-item__url">
                    {currentDetail.endpoint.targetUrl}
                  </dd>
                </div>
              </dl>
            </section>
          )}

          <section className="detail-card" aria-labelledby="payload-heading">
            <div className="detail-card__header">
              <h2 id="payload-heading" className="detail-card__section-title">
                Original JSON Payload
              </h2>
            </div>
            <pre className="payload-code">
              <code>{formatJsonPayload(currentDetail.payload)}</code>
            </pre>
          </section>

          <DeliveryAttemptsTimeline
            organizationId={orgId}
            eventId={currentDetail.id}
            reloadToken={reloadToken}
          />
        </div>
      )}

      {isRetryModalOpen && currentDetail && (
        <ManualRetryModal
          eventId={currentDetail.eventId}
          nextAttemptNumber={currentDetail.attemptCount + 1}
          retrying={retrying}
          onCancel={() => setIsRetryModalOpen(false)}
          onConfirm={() => {
            void handleConfirmManualRetry()
          }}
        />
      )}
    </div>
  )
}
