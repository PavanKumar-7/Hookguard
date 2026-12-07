import { useEffect, useRef, useState } from 'react'
import { ApiRequestError } from '../api/apiError'
import {
  deactivateWebhookEndpoint,
  deleteWebhookEndpoint,
  fetchEndpoints,
  reactivateWebhookEndpoint,
  rotateEndpointSecret,
} from '../api/endpointsApi'
import { CreateEndpointModal } from '../components/CreateEndpointModal'
import { EmptyOrganizationPanel } from '../components/EmptyOrganizationPanel'
import { Modal } from '../components/Modal'
import { SigningSecretModal } from '../components/SigningSecretModal'
import { useOrganization } from '../hooks/useOrganization'
import type {
  CreateWebhookEndpointResponse,
  WebhookEndpoint,
} from '../types/WebhookEndpoint'

type PendingAction =
  | { type: 'rotate'; endpoint: WebhookEndpoint }
  | { type: 'deactivate'; endpoint: WebhookEndpoint }
  | { type: 'reactivate'; endpoint: WebhookEndpoint }
  | { type: 'delete'; endpoint: WebhookEndpoint }

type ActionFeedback = {
  tone: 'success' | 'error'
  message: string
}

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
  const [secretModalState, setSecretModalState] = useState<{
    endpoint: CreateWebhookEndpointResponse
    mode: 'created' | 'rotated'
  } | null>(null)
  const [pendingAction, setPendingAction] = useState<PendingAction | null>(null)
  const [actionBusy, setActionBusy] = useState(false)
  const [actionError, setActionError] = useState<string | null>(null)
  const [feedback, setFeedback] = useState<ActionFeedback | null>(null)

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
        const data = await fetchEndpoints(requestOrgId, true, controller.signal)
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

  const orgId = activeOrganizationId
  const loading = loadedKey !== requestKey
  const currentData =
    endpointsState && endpointsState.orgId === orgId ? endpointsState : null
  const endpoints = currentData?.items ?? []
  const error = currentData?.error ?? null
  const canManageEndpoints = activeRole === 'OWNER' || activeRole === 'ADMIN'
  const activeCount = endpoints.filter((ep) => ep.active).length

  function triggerReload() {
    setReloadToken((count) => count + 1)
  }

  function handleEndpointCreated(created: CreateWebhookEndpointResponse) {
    setIsCreateModalOpen(false)
    setFeedback({
      tone: 'success',
      message: `Created endpoint #${created.id} (${created.name}).`,
    })
    setSecretModalState({ endpoint: created, mode: 'created' })
    triggerReload()
  }

  function handleSecretModalClose() {
    setSecretModalState(null)
  }

  function openActionConfirm(action: PendingAction) {
    setActionError(null)
    setPendingAction(action)
  }

  async function handleConfirmPendingAction() {
    if (!pendingAction || actionBusy) {
      return
    }
    setActionBusy(true)
    setActionError(null)
    try {
      switch (pendingAction.type) {
        case 'rotate': {
          const rotated = await rotateEndpointSecret(
            orgId,
            pendingAction.endpoint.id,
          )
          setPendingAction(null)
          setFeedback({
            tone: 'success',
            message: `Rotated signing secret for endpoint #${rotated.id}. Update webhook senders immediately.`,
          })
          setSecretModalState({ endpoint: rotated, mode: 'rotated' })
          break
        }
        case 'deactivate': {
          const updated = await deactivateWebhookEndpoint(
            orgId,
            pendingAction.endpoint.id,
          )
          setPendingAction(null)
          setFeedback({
            tone: 'success',
            message: `Endpoint #${updated.id} (${updated.name}) deactivated.`,
          })
          triggerReload()
          break
        }
        case 'reactivate': {
          const updated = await reactivateWebhookEndpoint(
            orgId,
            pendingAction.endpoint.id,
          )
          setPendingAction(null)
          setFeedback({
            tone: 'success',
            message: `Endpoint #${updated.id} (${updated.name}) reactivated.`,
          })
          triggerReload()
          break
        }
        case 'delete': {
          const deletedId = pendingAction.endpoint.id
          const deletedName = pendingAction.endpoint.name
          await deleteWebhookEndpoint(orgId, deletedId)
          setPendingAction(null)
          setFeedback({
            tone: 'success',
            message: `Deleted endpoint #${deletedId} (${deletedName}).`,
          })
          triggerReload()
          break
        }
      }
    } catch (err) {
      if (err instanceof ApiRequestError && err.status === 403) {
        setActionError(
          'Permission denied (403): only OWNER or ADMIN members can manage endpoints.',
        )
      } else {
        setActionError(
          err instanceof Error ? err.message : 'Endpoint operation failed.',
        )
      }
    } finally {
      setActionBusy(false)
    }
  }

  function getPendingActionCopy(action: PendingAction): {
    title: string
    description: string
    confirmLabel: string
    danger: boolean
  } {
    switch (action.type) {
      case 'rotate':
        return {
          title: 'Rotate Signing Secret',
          description: `Rotating the signing secret for #${action.endpoint.id} (${action.endpoint.name}) immediately invalidates the old secret. You will be shown the new secret once.`,
          confirmLabel: 'Rotate Secret',
          danger: true,
        }
      case 'deactivate':
        return {
          title: 'Deactivate Endpoint',
          description: `Deactivating #${action.endpoint.id} (${action.endpoint.name}) rejects new incoming webhooks and pauses deliveries without deleting existing event history.`,
          confirmLabel: 'Deactivate Endpoint',
          danger: false,
        }
      case 'reactivate':
        return {
          title: 'Reactivate Endpoint',
          description: `Reactivating #${action.endpoint.id} (${action.endpoint.name}) resumes webhook ingestion and delivery attempts for this endpoint.`,
          confirmLabel: 'Reactivate Endpoint',
          danger: false,
        }
      case 'delete':
        return {
          title: 'Delete Endpoint',
          description: `Permanently delete #${action.endpoint.id} (${action.endpoint.name})? Deletion is permitted only if no webhook events or delivery attempts exist for this endpoint.`,
          confirmLabel: 'Delete Endpoint',
          danger: true,
        }
    }
  }

  const pendingCopy = pendingAction ? getPendingActionCopy(pendingAction) : null

  return (
    <div className="endpoints-page">
      <div className="page-toolbar">
        <p className="page-toolbar__meta">
          {loading
            ? 'Syncing endpoints...'
            : `${endpoints.length} ${endpoints.length === 1 ? 'endpoint' : 'endpoints'} (${activeCount} active)`}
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
            disabled={!canManageEndpoints}
            title={
              canManageEndpoints
                ? 'Create a new webhook endpoint'
                : 'Only OWNER or ADMIN members can create endpoints'
            }
          >
            Create Endpoint
          </button>
        </div>
      </div>

      {!canManageEndpoints && (
        <div className="form-alert form-alert--warning" role="status">
          Read-only <strong>MEMBER</strong> access: you can view endpoints,
          while creating, rotating secrets, deactivating, or deleting endpoints
          requires <strong>ADMIN</strong> or <strong>OWNER</strong> permissions.
        </div>
      )}

      {feedback && (
        <div
          className={
            feedback.tone === 'success'
              ? 'notification-banner notification-banner--success'
              : 'form-alert form-alert--error'
          }
          role="status"
        >
          <div className="notification-banner__content">
            <p className="notification-banner__message">{feedback.message}</p>
          </div>
          <button
            type="button"
            className="btn btn--ghost btn--sm"
            onClick={() => setFeedback(null)}
          >
            Dismiss
          </button>
        </div>
      )}

      {loading && endpoints.length === 0 && (
        <section className="status-panel" aria-live="polite">
          <p className="status-panel__text">Loading webhook endpoints...</p>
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
          <h2 className="empty-state__title">No webhook endpoints yet</h2>
          <p className="status-panel__text">
            {canManageEndpoints
              ? 'Create an endpoint to generate a signing secret and begin receiving signed webhook events.'
              : 'No endpoints have been configured in this organization yet.'}
          </p>
        </section>
      )}

      {error === null && endpoints.length > 0 && (
        <section className="table-card" aria-label="Webhook endpoints">
          <div className="table-scroll">
            <table className="data-table">
              <thead>
                <tr>
                  <th>ID</th>
                  <th>Name</th>
                  <th>Destination URL</th>
                  <th>Status</th>
                  {canManageEndpoints && <th>Actions</th>}
                </tr>
              </thead>
              <tbody>
                {endpoints.map((endpoint) => (
                  <tr key={endpoint.id}>
                    <td className="data-table__id">#{endpoint.id}</td>
                    <td className="data-table__name">{endpoint.name}</td>
                    <td className="data-table__url mono-wrap">
                      {endpoint.targetUrl}
                    </td>
                    <td>
                      <span
                        className={`status-badge ${
                          endpoint.active
                            ? 'status-badge--active'
                            : 'status-badge--inactive'
                        }`}
                      >
                        {endpoint.active ? 'Active' : 'Inactive'}
                      </span>
                    </td>
                    {canManageEndpoints && (
                      <td>
                        <div className="table-actions">
                          <button
                            type="button"
                            className="btn btn--secondary btn--sm"
                            onClick={() =>
                              openActionConfirm({ type: 'rotate', endpoint })
                            }
                          >
                            Rotate Secret
                          </button>
                          {endpoint.active ? (
                            <button
                              type="button"
                              className="btn btn--secondary btn--sm"
                              onClick={() =>
                                openActionConfirm({
                                  type: 'deactivate',
                                  endpoint,
                                })
                              }
                            >
                              Deactivate
                            </button>
                          ) : (
                            <button
                              type="button"
                              className="btn btn--secondary btn--sm"
                              onClick={() =>
                                openActionConfirm({
                                  type: 'reactivate',
                                  endpoint,
                                })
                              }
                            >
                              Reactivate
                            </button>
                          )}
                          <button
                            type="button"
                            className="btn btn--danger-ghost btn--sm"
                            onClick={() =>
                              openActionConfirm({ type: 'delete', endpoint })
                            }
                          >
                            Delete
                          </button>
                        </div>
                      </td>
                    )}
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </section>
      )}

      {isCreateModalOpen && canManageEndpoints && (
        <CreateEndpointModal
          organizationId={orgId}
          onClose={() => setIsCreateModalOpen(false)}
          onCreated={handleEndpointCreated}
        />
      )}

      {secretModalState && (
        <SigningSecretModal
          endpoint={secretModalState.endpoint}
          mode={secretModalState.mode}
          onClose={handleSecretModalClose}
        />
      )}

      {pendingAction && pendingCopy && (
        <Modal
          title={pendingCopy.title}
          onClose={() => {
            if (!actionBusy) {
              setPendingAction(null)
              setActionError(null)
            }
          }}
          disableClose={actionBusy}
        >
          <div className="endpoint-form">
            {actionError && (
              <div className="form-alert form-alert--error" role="alert">
                {actionError}
              </div>
            )}
            <p className="status-panel__text">{pendingCopy.description}</p>
            <div className="modal-actions">
              <button
                type="button"
                className="btn btn--ghost"
                disabled={actionBusy}
                onClick={() => {
                  setPendingAction(null)
                  setActionError(null)
                }}
              >
                Cancel
              </button>
              <button
                type="button"
                className={`btn ${
                  pendingCopy.danger ? 'btn--danger' : 'btn--primary'
                }`}
                disabled={actionBusy}
                onClick={() => void handleConfirmPendingAction()}
              >
                {actionBusy ? 'Working...' : pendingCopy.confirmLabel}
              </button>
            </div>
          </div>
        </Modal>
      )}
    </div>
  )
}
