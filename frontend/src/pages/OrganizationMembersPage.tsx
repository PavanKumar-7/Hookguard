import { useEffect, useRef, useState, type FormEvent } from 'react'
import { ApiRequestError } from '../api/apiError'
import {
  addOrganizationMember,
  fetchOrganizationMembers,
  removeOrganizationMember,
  updateOrganizationMemberRole,
} from '../api/organizationsApi'
import { EmptyOrganizationPanel } from '../components/EmptyOrganizationPanel'
import { Modal } from '../components/Modal'
import { useAuth } from '../hooks/useAuth'
import { useOrganization } from '../hooks/useOrganization'
import type { OrganizationRole } from '../types/Auth'
import type { OrganizationMember } from '../types/Organization'
import { formatTimestamp } from '../utils/dateFormat'

const ALL_ROLES: OrganizationRole[] = ['MEMBER', 'ADMIN', 'OWNER']
const ADMIN_ASSIGNABLE_ROLES: OrganizationRole[] = ['MEMBER', 'ADMIN']

type PageFeedback = {
  tone: 'success' | 'error'
  title: string
  message: string
}

function formatOrgMutationError(
  err: unknown,
  context: {
    action: 'add' | 'update' | 'remove' | 'delete'
  },
): string {
  if (err instanceof ApiRequestError) {
    if (err.status === 403) {
      return 'Permission denied (403): your current role does not allow this action.'
    }
    if (err.status === 404) {
      switch (context.action) {
        case 'add':
          return 'No enabled user account was found for that email address (404).'
        case 'update':
        case 'remove':
          return 'That membership could not be found in the active organization (404).'
        case 'delete':
          return 'The organization could not be found (404).'
      }
    }
    if (err.status === 409) {
      return err.message
    }
    return err.message
  }
  return err instanceof Error ? err.message : 'Request failed.'
}

export function OrganizationMembersPage() {
  const { user } = useAuth()
  const {
    activeOrganization,
    activeOrganizationId,
    activeRole,
    refreshOrganizations,
    deleteOrganization,
  } = useOrganization()

  const activeOrgIdRef = useRef<number | null>(activeOrganizationId)

  const [membersState, setMembersState] = useState<{
    orgId: number
    items: OrganizationMember[]
    error: string | null
  } | null>(null)
  const [loadedKey, setLoadedKey] = useState<string | null>(null)
  const [reloadToken, setReloadToken] = useState(0)

  const requestKey =
    activeOrganizationId !== null
      ? `${activeOrganizationId}:${reloadToken}`
      : null

  const [inviteEmail, setInviteEmail] = useState('')
  const [inviteRole, setInviteRole] = useState<OrganizationRole>('MEMBER')
  const [inviteEmailError, setInviteEmailError] = useState<string | null>(null)
  const [addingMember, setAddingMember] = useState(false)

  const [updatingMemberId, setUpdatingMemberId] = useState<number | null>(null)
  const [pendingRemoveMember, setPendingRemoveMember] =
    useState<OrganizationMember | null>(null)
  const [removingMember, setRemovingMember] = useState(false)

  const [isDeleteOrgModalOpen, setIsDeleteOrgModalOpen] = useState(false)
  const [deletingOrg, setDeletingOrg] = useState(false)

  const [feedback, setFeedback] = useState<PageFeedback | null>(null)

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

    async function loadMembers() {
      try {
        const data = await fetchOrganizationMembers(
          requestOrgId,
          controller.signal,
        )
        if (
          controller.signal.aborted ||
          activeOrgIdRef.current !== requestOrgId
        ) {
          return
        }
        setMembersState({ orgId: requestOrgId, items: data, error: null })
      } catch (err) {
        if (
          controller.signal.aborted ||
          activeOrgIdRef.current !== requestOrgId
        ) {
          return
        }
        setMembersState({
          orgId: requestOrgId,
          items: [],
          error:
            err instanceof Error
              ? err.message
              : 'Unable to load organization members.',
        })
      } finally {
        if (
          !controller.signal.aborted &&
          activeOrgIdRef.current === requestOrgId
        ) {
          setLoadedKey(keyForRequest)
        }
      }
    }

    void loadMembers()

    return () => {
      controller.abort()
    }
  }, [activeOrganizationId, requestKey])

  if (activeOrganizationId === null || activeOrganization === null) {
    return <EmptyOrganizationPanel />
  }

  const loading = loadedKey !== requestKey
  const currentMembersData =
    membersState && membersState.orgId === activeOrganizationId
      ? membersState
      : null
  const members = currentMembersData?.items ?? []
  const loadError = currentMembersData?.error ?? null

  const orgId = activeOrganizationId
  const orgName = activeOrganization.name
  const canManageMembers = activeRole === 'OWNER' || activeRole === 'ADMIN'
  const isOwner = activeRole === 'OWNER'
  const assignableRoles = isOwner ? ALL_ROLES : ADMIN_ASSIGNABLE_ROLES
  const isDefaultOrganization = orgName === 'Default Organization'

  function canManageTargetMember(member: OrganizationMember): boolean {
    if (!canManageMembers) {
      return false
    }
    if (isOwner) {
      return true
    }
    return member.role !== 'OWNER'
  }

  async function handleAddMember(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()

    const trimmedEmail = inviteEmail.trim()
    if (!trimmedEmail) {
      setInviteEmailError('User email is required.')
      return
    }
    if (!/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(trimmedEmail)) {
      setInviteEmailError('Enter a valid email address.')
      return
    }

    const targetRole: OrganizationRole =
      !isOwner && inviteRole === 'OWNER' ? 'ADMIN' : inviteRole

    setInviteEmailError(null)
    setFeedback(null)
    setAddingMember(true)

    try {
      const added = await addOrganizationMember(orgId, {
        email: trimmedEmail,
        role: targetRole,
      })
      if (activeOrgIdRef.current !== orgId) {
        return
      }
      setMembersState((prev) =>
        prev && prev.orgId === orgId
          ? { ...prev, items: [...prev.items, added] }
          : { orgId, items: [added], error: null },
      )
      setInviteEmail('')
      setInviteRole('MEMBER')
      setFeedback({
        tone: 'success',
        title: 'Member added',
        message: `${added.email} joined ${orgName} as ${added.role}.`,
      })
    } catch (err) {
      if (activeOrgIdRef.current !== orgId) {
        return
      }
      setFeedback({
        tone: 'error',
        title: 'Unable to add member',
        message: formatOrgMutationError(err, { action: 'add' }),
      })
    } finally {
      if (activeOrgIdRef.current === orgId) {
        setAddingMember(false)
      }
    }
  }

  async function handleRoleChange(
    member: OrganizationMember,
    nextRole: OrganizationRole,
  ) {
    if (nextRole === member.role || updatingMemberId !== null) {
      return
    }

    setFeedback(null)
    setUpdatingMemberId(member.id)

    try {
      const updated = await updateOrganizationMemberRole(orgId, member.id, {
        role: nextRole,
      })
      if (activeOrgIdRef.current !== orgId) {
        return
      }
      setMembersState((prev) =>
        prev && prev.orgId === orgId
          ? {
              ...prev,
              items: prev.items.map((item) =>
                item.id === updated.id ? updated : item,
              ),
            }
          : prev,
      )
      setFeedback({
        tone: 'success',
        title: 'Member role updated',
        message: `${updated.email} is now ${updated.role}.`,
      })
      if (user && updated.userId === user.id) {
        await refreshOrganizations().catch(() => undefined)
      }
    } catch (err) {
      if (activeOrgIdRef.current !== orgId) {
        return
      }
      setFeedback({
        tone: 'error',
        title: 'Unable to update role',
        message: formatOrgMutationError(err, { action: 'update' }),
      })
    } finally {
      if (activeOrgIdRef.current === orgId) {
        setUpdatingMemberId(null)
      }
    }
  }

  async function handleConfirmRemoveMember() {
    if (!pendingRemoveMember || removingMember) {
      return
    }
    const target = pendingRemoveMember
    setRemovingMember(true)
    setFeedback(null)

    try {
      await removeOrganizationMember(orgId, target.id)
      if (activeOrgIdRef.current !== orgId) {
        return
      }
      setPendingRemoveMember(null)
      if (user && target.userId === user.id) {
        await refreshOrganizations().catch(() => undefined)
        return
      }
      setMembersState((prev) =>
        prev && prev.orgId === orgId
          ? {
              ...prev,
              items: prev.items.filter((item) => item.id !== target.id),
            }
          : prev,
      )
      setFeedback({
        tone: 'success',
        title: 'Member removed',
        message: `${target.email} was removed from ${orgName}.`,
      })
    } catch (err) {
      if (activeOrgIdRef.current !== orgId) {
        return
      }
      setPendingRemoveMember(null)
      setFeedback({
        tone: 'error',
        title: 'Unable to remove member',
        message: formatOrgMutationError(err, { action: 'remove' }),
      })
    } finally {
      if (activeOrgIdRef.current === orgId) {
        setRemovingMember(false)
      }
    }
  }

  async function handleConfirmDeleteOrganization() {
    if (deletingOrg) {
      return
    }
    setDeletingOrg(true)
    setFeedback(null)

    try {
      await deleteOrganization(orgId)
      setIsDeleteOrgModalOpen(false)
    } catch (err) {
      setIsDeleteOrgModalOpen(false)
      setFeedback({
        tone: 'error',
        title: 'Unable to delete organization',
        message: formatOrgMutationError(err, { action: 'delete' }),
      })
    } finally {
      setDeletingOrg(false)
    }
  }

  return (
    <div className="org-page">
      <div className="page-toolbar">
        <div className="org-summary-meta">
          <span className="org-summary-meta__name">{orgName}</span>
          <span className="org-summary-meta__id tabular-nums">ID #{orgId}</span>
          {activeRole && (
            <span className={`role-badge role-badge--${activeRole.toLowerCase()}`}>
              Your role: {activeRole}
            </span>
          )}
        </div>

        <div className="page-toolbar__actions">
          <button
            type="button"
            className="btn btn--secondary"
            onClick={() => setReloadToken((n) => n + 1)}
            disabled={loading}
          >
            {loading ? 'Refreshing...' : 'Refresh'}
          </button>
        </div>
      </div>

      {feedback && (
        <div
          className={`notification-banner notification-banner--${feedback.tone}`}
          role={feedback.tone === 'error' ? 'alert' : 'status'}
        >
          <div className="notification-banner__content">
            <strong className="notification-banner__title">{feedback.title}</strong>
            <p className="notification-banner__message">{feedback.message}</p>
          </div>
          <button
            type="button"
            className="btn btn--ghost notification-banner__close"
            onClick={() => setFeedback(null)}
            aria-label="Dismiss message"
          >
            Dismiss
          </button>
        </div>
      )}

      {!canManageMembers && (
        <div className="form-alert form-alert--warning" role="status">
          You have read-only <strong>MEMBER</strong> access in this
          organization. Ask an <strong>OWNER</strong> or <strong>ADMIN</strong>{' '}
          to invite members or adjust roles.
        </div>
      )}

      {canManageMembers && (
        <section className="detail-card" aria-labelledby="add-member-heading">
          <div className="detail-card__header">
            <div>
              <h2 id="add-member-heading" className="detail-card__section-title">
                Add Member
              </h2>
              <p className="detail-card__subtitle">
                Add an existing registered HookGuard user by email address.
              </p>
            </div>
          </div>

          <form
            className="invite-form"
            onSubmit={handleAddMember}
            noValidate
          >
            <div className="form-field invite-form__email">
              <label className="form-label" htmlFor="invite-member-email">
                User Email
              </label>
              <input
                id="invite-member-email"
                type="email"
                className={`form-input ${inviteEmailError ? 'form-input--error' : ''}`}
                placeholder="teammate@company.com"
                value={inviteEmail}
                onChange={(event) => {
                  setInviteEmail(event.target.value)
                  if (inviteEmailError) {
                    setInviteEmailError(null)
                  }
                }}
                disabled={addingMember}
              />
              {inviteEmailError && (
                <p className="form-error">{inviteEmailError}</p>
              )}
            </div>

            <div className="form-field invite-form__role">
              <label className="form-label" htmlFor="invite-member-role">
                Role
              </label>
              <select
                id="invite-member-role"
                className="form-select"
                value={inviteRole}
                onChange={(event) =>
                  setInviteRole(event.target.value as OrganizationRole)
                }
                disabled={addingMember}
              >
                {assignableRoles.map((roleOption) => (
                  <option key={roleOption} value={roleOption}>
                    {roleOption}
                  </option>
                ))}
              </select>
            </div>

            <div className="invite-form__submit">
              <button
                type="submit"
                className="btn btn--primary"
                disabled={addingMember}
              >
                {addingMember ? 'Adding...' : 'Add Member'}
              </button>
            </div>
          </form>

          {!isOwner && (
            <p className="form-hint invite-form__hint">
              Admins can assign MEMBER or ADMIN roles. Only an OWNER can grant
              the OWNER role.
            </p>
          )}
        </section>
      )}

      {loading && members.length === 0 && (
        <section className="status-panel" aria-live="polite">
          <p className="status-panel__text">Loading organization members...</p>
        </section>
      )}

      {!loading && loadError !== null && (
        <section className="status-panel status-panel--error" role="alert">
          <h2 className="status-panel__heading">Unable to load members</h2>
          <p className="status-panel__text">{loadError}</p>
        </section>
      )}

      {!loading && loadError === null && members.length === 0 && (
        <section className="status-panel empty-state">
          <h2 className="empty-state__title">No members found</h2>
          <p className="status-panel__text">
            No memberships were returned for this organization.
          </p>
        </section>
      )}

      {loadError === null && members.length > 0 && (
        <section className="table-card" aria-label="Organization members">
          <div className="table-scroll">
            <table className="data-table">
              <thead>
                <tr>
                  <th>Member</th>
                  <th>Email</th>
                  <th>Role</th>
                  <th>Added</th>
                  {canManageMembers && <th>Actions</th>}
                </tr>
              </thead>
              <tbody>
                {members.map((member) => {
                  const isCurrentUser = user !== null && member.userId === user.id
                  const rowEditable = canManageTargetMember(member)
                  const isUpdating = updatingMemberId === member.id
                  const allowedRowRoles = isOwner
                    ? ALL_ROLES
                    : ADMIN_ASSIGNABLE_ROLES

                  return (
                    <tr key={member.id}>
                      <td className="data-table__name">
                        {member.name}
                        {isCurrentUser && (
                          <span className="self-pill">You</span>
                        )}
                      </td>
                      <td className="data-table__url mono-wrap">{member.email}</td>
                      <td>
                        {rowEditable ? (
                          <select
                            className="form-select member-role-select"
                            value={member.role}
                            onChange={(event) =>
                              void handleRoleChange(
                                member,
                                event.target.value as OrganizationRole,
                              )
                            }
                            disabled={isUpdating || removingMember}
                            aria-label={`Role for ${member.email}`}
                          >
                            {allowedRowRoles.map((roleOption) => (
                              <option key={roleOption} value={roleOption}>
                                {roleOption}
                              </option>
                            ))}
                          </select>
                        ) : (
                          <span
                            className={`role-badge role-badge--${member.role.toLowerCase()}`}
                          >
                            {member.role}
                          </span>
                        )}
                      </td>
                      <td className="data-table__timestamp">
                        {formatTimestamp(member.createdAt)}
                      </td>
                      {canManageMembers && (
                        <td>
                          {rowEditable ? (
                            <button
                              type="button"
                              className="btn btn--danger-ghost"
                              onClick={() => setPendingRemoveMember(member)}
                              disabled={isUpdating || removingMember}
                            >
                              Remove
                            </button>
                          ) : (
                            <span className="form-hint">Owner protected</span>
                          )}
                        </td>
                      )}
                    </tr>
                  )
                })}
              </tbody>
            </table>
          </div>
        </section>
      )}

      {isOwner && (
        <section
          className="detail-card danger-card"
          aria-labelledby="danger-zone-heading"
        >
          <div className="danger-card__body">
            <div>
              <h2
                id="danger-zone-heading"
                className="detail-card__section-title danger-card__title"
              >
                Delete Organization
              </h2>
              <p className="detail-card__subtitle">
                {isDefaultOrganization
                  ? 'Default Organization preserves legacy webhook infrastructure and cannot be deleted.'
                  : 'Permanently delete this organization. Only empty organizations without endpoints or events can be deleted.'}
              </p>
            </div>
            <button
              type="button"
              className="btn btn--danger"
              onClick={() => setIsDeleteOrgModalOpen(true)}
              disabled={isDefaultOrganization || deletingOrg}
            >
              Delete Organization
            </button>
          </div>
        </section>
      )}

      {pendingRemoveMember && (
        <Modal
          title="Remove Organization Member"
          onClose={() => setPendingRemoveMember(null)}
          disableClose={removingMember}
        >
          <div className="secret-dialog">
            <p className="modal-description">
              Remove <strong>{pendingRemoveMember.name}</strong> (
              <code>{pendingRemoveMember.email}</code>) from{' '}
              <strong>{orgName}</strong>?
            </p>
            <p className="status-panel__text">
              They will immediately lose access to this organization&apos;s
              endpoints, events, and delivery logs.
            </p>
            <div className="modal-actions">
              <button
                type="button"
                className="btn btn--ghost"
                onClick={() => setPendingRemoveMember(null)}
                disabled={removingMember}
              >
                Cancel
              </button>
              <button
                type="button"
                className="btn btn--danger"
                onClick={() => void handleConfirmRemoveMember()}
                disabled={removingMember}
              >
                {removingMember ? 'Removing...' : 'Confirm Remove'}
              </button>
            </div>
          </div>
        </Modal>
      )}

      {isDeleteOrgModalOpen && (
        <Modal
          title="Delete Organization"
          onClose={() => setIsDeleteOrgModalOpen(false)}
          disableClose={deletingOrg}
        >
          <div className="secret-dialog">
            <p className="modal-description">
              Delete organization <strong>{orgName}</strong> (ID #{orgId})?
            </p>
            <p className="status-panel__text">
              This action permanently removes the organization and all remaining
              memberships. Organizations with existing endpoints or events will
              be rejected by the server.
            </p>
            <div className="modal-actions">
              <button
                type="button"
                className="btn btn--ghost"
                onClick={() => setIsDeleteOrgModalOpen(false)}
                disabled={deletingOrg}
              >
                Cancel
              </button>
              <button
                type="button"
                className="btn btn--danger"
                onClick={() => void handleConfirmDeleteOrganization()}
                disabled={deletingOrg}
              >
                {deletingOrg ? 'Deleting...' : 'Confirm Delete'}
              </button>
            </div>
          </div>
        </Modal>
      )}
    </div>
  )
}
