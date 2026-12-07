import { Link } from 'react-router-dom'
import { EmptyOrganizationPanel } from '../components/EmptyOrganizationPanel'
import { useOrganization } from '../hooks/useOrganization'

export function DeliveryAttemptsPage() {
  const { activeOrganizationId } = useOrganization()

  if (activeOrganizationId === null) {
    return <EmptyOrganizationPanel />
  }

  return (
    <div className="attempts-guide-page">
      <section className="detail-card" aria-labelledby="attempts-guide-heading">
        <span className="placeholder-panel__badge">Per-Event Timeline</span>
        <h2 id="attempts-guide-heading" className="placeholder-panel__title">
          Inspect Delivery Attempts by Event
        </h2>
        <p className="placeholder-panel__description">
          HookGuard records outbound HTTP delivery attempts per webhook event via{' '}
          <code>GET /api/events/{'{id}'}/attempts</code> for your active organization.
          Open the Events list and select any event to view its chronological delivery
          timeline, HTTP status codes, latencies, response body summaries, and sanitized
          network errors.
        </p>

        <div className="attempts-guide-actions">
          <Link to="/events" className="btn btn--primary btn--link">
            Browse Webhook Events →
          </Link>
          <Link to="/" className="btn btn--secondary btn--link">
            View Delivery Overview
          </Link>
        </div>
      </section>
    </div>
  )
}
