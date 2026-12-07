import { useEffect, useState } from 'react'
import { fetchDeliveryAttempts } from '../api/attemptsApi'
import type { DeliveryAttempt } from '../types/DeliveryAttempt'
import { formatTimestamp } from '../utils/dateFormat'

export type DeliveryAttemptsTimelineProps = {
  organizationId: number
  eventId: number
  reloadToken?: number
}

function compareAttemptsOldestFirst(
  a: DeliveryAttempt,
  b: DeliveryAttempt,
): number {
  const timeDiff = Date.parse(a.attemptedAt) - Date.parse(b.attemptedAt)
  if (!Number.isNaN(timeDiff) && timeDiff !== 0) {
    return timeDiff
  }
  return a.attemptNumber - b.attemptNumber
}

export function DeliveryAttemptsTimeline({
  organizationId,
  eventId,
  reloadToken = 0,
}: DeliveryAttemptsTimelineProps) {
  const requestKey = `${organizationId}:${eventId}:${reloadToken}`
  const [attempts, setAttempts] = useState<DeliveryAttempt[]>([])
  const [loadedKey, setLoadedKey] = useState<string | null>(null)
  const [error, setError] = useState<string | null>(null)

  useEffect(() => {
    const controller = new AbortController()

    async function loadAttempts() {
      try {
        const data = await fetchDeliveryAttempts(
          organizationId,
          eventId,
          controller.signal,
        )
        const sorted = [...data].sort(compareAttemptsOldestFirst)
        setAttempts(sorted)
        setError(null)
      } catch (err) {
        if (err instanceof DOMException && err.name === 'AbortError') {
          return
        }
        const message =
          err instanceof Error
            ? err.message
            : 'Unable to load delivery attempts for this event.'
        setAttempts([])
        setError(message)
      } finally {
        if (!controller.signal.aborted) {
          setLoadedKey(requestKey)
        }
      }
    }

    void loadAttempts()

    return () => {
      controller.abort()
    }
  }, [organizationId, eventId, requestKey])

  const isLoading = loadedKey !== requestKey

  return (
    <section className="detail-card" aria-labelledby="delivery-attempts-heading">
      <div className="detail-card__header">
        <div>
          <h2 id="delivery-attempts-heading" className="detail-card__section-title">
            Delivery Attempts
          </h2>
          <p className="detail-card__subtitle">
            Chronological outbound delivery log (oldest first)
          </p>
        </div>
        {!isLoading && error === null && (
          <span className="attempts-count tabular-nums">
            {attempts.length} {attempts.length === 1 ? 'attempt' : 'attempts'}
          </span>
        )}
      </div>

      {isLoading && (
        <p className="status-panel__text" aria-live="polite">
          Loading delivery attempts...
        </p>
      )}

      {!isLoading && error !== null && (
        <div className="form-alert form-alert--error" role="alert">
          {error}
        </div>
      )}

      {!isLoading && error === null && attempts.length === 0 && (
        <p className="status-panel__text">
          No delivery attempts recorded yet. Eligible events are processed by the delivery scheduler.
        </p>
      )}

      {!isLoading && error === null && attempts.length > 0 && (
        <ol className="attempts-timeline">
          {attempts.map((attempt) => (
            <li key={attempt.id} className="timeline-item">
              <span
                className={`timeline-item__marker ${
                  attempt.success
                    ? 'timeline-item__marker--success'
                    : 'timeline-item__marker--failure'
                }`}
                aria-hidden="true"
              />

              <div className="timeline-item__card">
                <div className="timeline-item__header">
                  <div className="timeline-item__title-group">
                    <span className="timeline-item__number tabular-nums">
                      Attempt #{attempt.attemptNumber}
                    </span>
                    <span
                      className={`status-badge ${
                        attempt.success
                          ? 'status-badge--delivered'
                          : 'status-badge--dead-letter'
                      }`}
                    >
                      {attempt.success ? 'Success' : 'Failed'}
                    </span>
                  </div>
                  <time
                    className="timeline-item__time tabular-nums"
                    dateTime={attempt.attemptedAt}
                  >
                    {formatTimestamp(attempt.attemptedAt, '—', true)}
                  </time>
                </div>

                <dl className="timeline-metrics">
                  <div className="timeline-metrics__item">
                    <dt>HTTP Status</dt>
                    <dd className="tabular-nums">
                      {attempt.httpStatus !== null
                        ? `HTTP ${attempt.httpStatus}`
                        : 'Unavailable'}
                    </dd>
                  </div>
                  <div className="timeline-metrics__item">
                    <dt>Duration</dt>
                    <dd className="tabular-nums">{attempt.durationMs} ms</dd>
                  </div>
                </dl>

                {attempt.errorMessage && (
                  <div className="attempt-detail-block attempt-detail-block--error">
                    <span className="attempt-detail-block__label">
                      Error Message
                    </span>
                    <p className="attempt-detail-block__text">
                      {attempt.errorMessage}
                    </p>
                  </div>
                )}

                {attempt.responseBodySummary && (
                  <div className="attempt-detail-block">
                    <span className="attempt-detail-block__label">
                      Response Body Summary
                    </span>
                    <pre className="attempt-response">
                      <code>{attempt.responseBodySummary}</code>
                    </pre>
                  </div>
                )}
              </div>
            </li>
          ))}
        </ol>
      )}
    </section>
  )
}
