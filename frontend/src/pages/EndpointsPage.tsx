import { useEffect, useRef, useState } from 'react'
import { fetchActiveEndpoints } from '../api/endpointsApi'
import { CreateEndpointModal } from '../components/CreateEndpointModal'
import { EmptyOrganizationPanel } from '../components/EmptyOrganizationPanel'
import { SigningSecretModal } from '../components/SigningSecretModal'
import { useOrganization } from '../hooks/useOrganization'
import type {
  CreateWebhookEndpointResponse,
  WebhookEndpoint,
} from '../types/WebhookEndpoint'

export function EndpointsPage() {
  const { activeOrganizationId, activeRole } = useOrganization()
  const activeOrgIdRef = useRef<number | null>(activeOrganizationId)

  const [endpointsState, setEndpointsState] = useState<{
    orgId: number
    items: WebhookEndpoint[]
    error: string | null
  } | null>(null)
  const [loadedKey, setLoadedKey] = useState<string | null>(null)
  const [reloadToken, setReloadToken] = useState(0)
  const [isCreateModalOpen, setIsCreateModalOpen] = useState(false)
  const [createdSecretEndpoint, setCreatedSecretEndpoint] =
    useState<CreateWebhookEndpointResponse | null>(null)

  const requestKey =
    activeOrganizationId !== null
      ? `${activeOrganizationId}:${reloadToken}`
      : null

  useEffect(() => {
    activeOrgIdRef.current = activeOrganizationId
  }, [activeOrganizationId])

  useEffect(() => {
    if (activeOrganizationId === null || requestKey === null) {
      return
    }

    const requestOrgId = activeOrganizationId
    const keyForRequest = requestKey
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
            : 'Unable to fetch webhook endpoints from the server.'
        setEndpointsState({ orgId: requestOrgId, items: [], error: message })
      } finally {
        if (
          !controller.signal.aborted &&
          activeOrgIdRef.current === requestOrgId
        ) {
          setLoadedKey(keyForRequest)
        }
      }
    }

    void loadEndpoints()

    return () => {
      controller.abort()
    }
  }, [activeOrganizationId, requestKey])

  if (activeOrganizationId === null) {
    return <EmptyOrganizationPanel />
  }

  const loading = loadedKey !== requestKey
  const currentData =
    endpointsState && endpointsState.orgId === activeOrganizationId
      ? endpointsState
      : null
  const endpoints = currentData?.items ?? []
  const error = currentData?.error ?? null
  const canCreateEndpoint = activeRole === 'OWNER' || activeRole === 'ADMIN'

  function triggerReload() {
    setReloadToken((count) => count + 1)
  }

  function handleEndpointCreated(created: CreateWebhookEndpointResponse) {
    setIsCreateModalOpen(false)
    setCreatedSecretEndpoint(created)
    triggerReload()
  }

  function handleSecretModalClose() {
    setCreatedSecretEndpoint(null)
  }

  return (
    <div className="endpoints-page">
      <div className="page-toolbar">
        <p className="page-toolbar__meta">
          {loading
            ? 'Syncing active endpoints...'
            : `${endpoints.length} active ${endpoints.length === 1 ? 'endpoint' : 'endpoints'}`}
        </p>
        <div className="page-toolbar__actions">
          <button
            type="button"
            className="btn btn--secondary"
            onClick={triggerReload}
            disabled={loading}
          >
            {loading ? 'Refreshing...' : 'Refresh'}
          </button>
          <button
            type="button"
            className="btn btn--primary"
            onClick={() => setIsCreateModalOpen(true)}
            disabled={!canCreateEndpoint}
            title={
              canCreateEndpoint
                ? 'Create a new webhook endpoint'
                : 'Only OWNER or ADMIN members can create endpoints'
            }
          >
            Create Endpoint
          </button>
        </div>
      </div>

      {!canCreateEndpoint && (
        <div className="form-alert form-alert--warning" role="status">
          Read-only <strong>MEMBER</strong> access: you can view endpoints,
          while creating endpoints requires <strong>ADMIN</strong> or{' '}
          <strong>OWNER</strong> permissions.
        </div>
      )}

      {loading && endpoints.length === 0 && (
        <section className="status-panel" aria-live="polite">
          <p className="status-panel__text">Loading active webhook endpoints...</p>
        </section>
      )}

      {!loading && error !== null && (
        <section className="status-panel status-panel--error" role="alert">
          <h2 className="status-panel__heading">Unable to load webhook endpoints</h2>
          <p className="status-panel__text">{error}</p>
        </section>
      )}

      {!loading && error === null && endpoints.length === 0 && (
        <section className="status-panel empty-state">
          <h2 className="empty-state__title">No active webhook endpoints yet</h2>
          <p className="status-panel__text">
            {canCreateEndpoint
              ? 'Create an endpoint to generate a signing secret and begin receiving signed webhook events.'
              : 'No active endpoints have been configured in this organization yet.'}
          </p>
        </section>
      )}

      {error === null && endpoints.length > 0 && (
        <section className="table-card" aria-label="Active webhook endpoints">
          <div className="table-scroll">
            <table className="data-table">
              <thead>
                <tr>
                  <th>ID</th>
                  <th>Name</th>
                  <th>Destination URL</th>
                  <th>Status</th>
                </tr>
              </thead>
              <tbody>
                {endpoints.map((endpoint) => (
                  <tr key={endpoint.id}>
                    <td className="data-table__id">#{endpoint.id}</td>
                    <td className="data-table__name">{endpoint.name}</td>
                    <td className="data-table__url mono-wrap">{endpoint.targetUrl}</td>
                    <td>
                      <span className="status-badge status-badge--active">
                        {endpoint.active ? 'Active' : 'Inactive'}
                      </span>
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </section>
      )}

      {isCreateModalOpen && canCreateEndpoint && (
        <CreateEndpointModal
          organizationId={activeOrganizationId}
          onClose={() => setIsCreateModalOpen(false)}
          onCreated={handleEndpointCreated}
        />
      )}

      {createdSecretEndpoint && (
        <SigningSecretModal
          endpoint={createdSecretEndpoint}
          onClose={handleSecretModalClose}
        />
      )}
    </div>
  )
}
