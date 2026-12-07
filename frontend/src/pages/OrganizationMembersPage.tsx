import { useEffect, useRef, useState, type FormEvent } from 'react'
import { ApiRequestError } from '../api/apiError'
import {
  acceptOrganizationInvitation,
  createOrganizationInvitation,
  declineIncomingInvitation,
  fetchIncomingInvitations,
  fetchOrganizationInvitations,
  fetchOrganizationMembers,
  removeOrganizationMember,
  revokeOrganizationInvitation,
  updateOrganizationMemberRole,
} from '../api/organizationsApi'
import { EmptyOrganizationPanel } from '../components/EmptyOrganizationPanel'
import { Modal } from '../components/Modal'
import { useAuth } from '../hooks/useAuth'
import { useOrganization } from '../hooks/useOrganization'
import type { OrganizationRole } from '../types/Auth'
import type {
  CreateOrganizationInvitationResponse,
  IncomingOrganizationInvitation,
  OrganizationInvitation,
  OrganizationMember,
} from '../types/Organization'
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
    action: 'invite' | 'accept' | 'update' | 'remove' | 'revoke' | 'delete'
  },
): string {
  if (err instanceof ApiRequestError) {
    if (err.status === 403) {
      return 'Permission denied (403): your current role does not allow this action.'
    }
    if (err.status === 404) {
      switch (context.action) {
        case 'update':
        case 'remove':
          return 'That membership could not be found in the active organization (404).'
        case 'delete':
          return 'The organization could not be found (404).'
        default:
          return err.message
      }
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
    selectOrganization,
    deleteOrganization,
  } = useOrganization()

  const activeOrgIdRef = useRef<number | null>(activeOrganizationId)

  const [membersState, setMembersState] = useState<{
    orgId: number
    items: OrganizationMember[]
    error: string | null
  } | null>(null)
  const [invitationsState, setInvitationsState] = useState<{
    orgId: number
    items: OrganizationInvitation[]
  } | null>(null)
  const [incomingInvitations, setIncomingInvitations] = useState<
    IncomingOrganizationInvitation[]
  >([])
  const [loadedKey, setLoadedKey] = useState<string | null>(null)
  const [reloadToken, setReloadToken] = useState(0)

  const requestKey =
    activeOrganizationId !== null
      ? `${activeOrganizationId}:${reloadToken}`
      : null

  const [inviteEmail, setInviteEmail] = useState('')
  const [inviteRole, setInviteRole] = useState<OrganizationRole>('MEMBER')
  const [inviteEmailError, setInviteEmailError] = useState<string | null>(null)
  const [sendingInvite, setSendingInvite] = useState(false)
  const [createdInvitation, setCreatedInvitation] =
    useState<CreateOrganizationInvitationResponse | null>(null)
  const [tokenCopied, setTokenCopied] = useState(false)

  const [acceptTokenInput, setAcceptTokenInput] = useState('')
  const [acceptingInvite, setAcceptingInvite] = useState(false)

  const [updatingMemberId, setUpdatingMemberId] = useState<number | null>(null)
  const [pendingRemoveMember, setPendingRemoveMember] =
    useState<OrganizationMember | null>(null)
  const [removingMember, setRemovingMember] = useState(false)

  const [isDeleteOrgModalOpen, setIsDeleteOrgModalOpen] = useState(false)
  const [deletingOrg, setDeletingOrg] = useState(false)

  const [feedback, setFeedback] = useState<PageFeedback | null>(null)

  const canManageMembers = activeRole === 'OWNER' || activeRole === 'ADMIN'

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

    async function loadOrganizationData() {
      try {
        const [members, incoming] = await Promise.all([
          fetchOrganizationMembers(requestOrgId, controller.signal),
          fetchIncomingInvitations(controller.signal).catch(() => []),
        ])
        let orgInvites: OrganizationInvitation[] = []
        if (canManageMembers) {
          orgInvites = await fetchOrganizationInvitations(
            requestOrgId,
            controller.signal,
          ).catch(() => [])
        }
        if (
          controller.signal.aborted ||
          activeOrgIdRef.current !== requestOrgId
        ) {
          return
        }
        setMembersState({ orgId: requestOrgId, items: members, error: null })
        setInvitationsState({ orgId: requestOrgId, items: orgInvites })
        setIncomingInvitations(incoming)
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

    void loadOrganizationData()

    return () => {
      controller.abort()
    }
  }, [activeOrganizationId, requestKey, canManageMembers])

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
  const sentInvitations =
    invitationsState && invitationsState.orgId === activeOrganizationId
      ? invitationsState.items
      : []

  const orgId = activeOrganizationId
  const orgName = activeOrganization.name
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

  async function handleSendInvitation(event: FormEvent<HTMLFormElement>) {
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
    setSendingInvite(true)

    try {
      const created = await createOrganizationInvitation(orgId, {
        email: trimmedEmail,
        role: targetRole,
      })
      if (activeOrgIdRef.current !== orgId) {
        return
      }
      setCreatedInvitation(created)
      setTokenCopied(false)
      setInviteEmail('')
      setInviteRole('MEMBER')
      setReloadToken((n) => n + 1)
      setFeedback({
        tone: 'success',
        title: 'Invitation created',
        message: `Invitation created for ${created.invitedEmail} (${created.role}). Share the single-use token below directly with the recipient.`,
      })
    } catch (err) {
      if (activeOrgIdRef.current !== orgId) {
        return
      }
      setFeedback({
        tone: 'error',
        title: 'Unable to create invitation',
        message: formatOrgMutationError(err, { action: 'invite' }),
      })
    } finally {
      if (activeOrgIdRef.current === orgId) {
        setSendingInvite(false)
      }
    }
  }

  async function handleCopyInvitationToken(token: string) {
    if (!navigator.clipboard?.writeText) {
      return
    }
    try {
      await navigator.clipboard.writeText(token)
      setTokenCopied(true)
    } catch {
      // Ignore clipboard failures
    }
  }

  async function handleRevokeInvitation(invitation: OrganizationInvitation) {
    setFeedback(null)
    try {
      await revokeOrganizationInvitation(orgId, invitation.id)
      setReloadToken((n) => n + 1)
      setFeedback({
        tone: 'success',
        title: 'Invitation revoked',
        message: `Revoked invitation for ${invitation.invitedEmail}.`,
      })
    } catch (err) {
      setFeedback({
        tone: 'error',
        title: 'Unable to revoke invitation',
        message: formatOrgMutationError(err, { action: 'revoke' }),
      })
    }
  }

  async function handleAcceptInvitationSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    const trimmedToken = acceptTokenInput.trim()
    if (!trimmedToken || acceptingInvite) {
      return
    }
    setAcceptingInvite(true)
    setFeedback(null)
    try {
      const joinedOrg = await acceptOrganizationInvitation({ token: trimmedToken })
      setAcceptTokenInput('')
      await refreshOrganizations()
      selectOrganization(joinedOrg.id)
      setReloadToken((n) => n + 1)
      setFeedback({
        tone: 'success',
        title: 'Invitation accepted',
        message: `You joined ${joinedOrg.name} as ${joinedOrg.role}.`,
      })
    } catch (err) {
      setFeedback({
        tone: 'error',
        title: 'Unable to accept invitation',
        message: formatOrgMutationError(err, { action: 'accept' }),
      })
    } finally {
      setAcceptingInvite(false)
    }
  }

  async function handleDeclineIncoming(invitation: IncomingOrganizationInvitation) {
    setFeedback(null)
    try {
      await declineIncomingInvitation(invitation.id)
      setReloadToken((n) => n + 1)
      setFeedback({
        tone: 'success',
        title: 'Invitation declined',
        message: `Declined invitation to ${invitation.organizationName}.`,
      })
    } catch (err) {
      setFeedback({
        tone: 'error',
        title: 'Unable to decline invitation',
        message: formatOrgMutationError(err, { action: 'revoke' }),
      })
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
        <section className="detail-card" aria-labelledby="invite-member-heading">
          <div className="detail-card__header">
            <div>
              <h2 id="invite-member-heading" className="detail-card__section-title">
                Invite Member
              </h2>
              <p className="detail-card__subtitle">
                Send a consent-based, expiring single-use invitation. Recipients
                must sign in and accept before gaining organization access.
              </p>
            </div>
          </div>

          <form
            className="invite-form"
            onSubmit={handleSendInvitation}
            noValidate
          >
            <div className="form-field invite-form__email">
              <label className="form-label" htmlFor="invite-member-email">
                Recipient Email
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
                disabled={sendingInvite}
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
                disabled={sendingInvite}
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
                disabled={sendingInvite}
              >
                {sendingInvite ? 'Creating Invite...' : 'Send Invitation'}
              </button>
            </div>
          </form>

          {!isOwner && (
            <p className="form-hint invite-form__hint">
              Admins can invite MEMBER or ADMIN roles. Only an OWNER can invite
              with the OWNER role.
            </p>
          )}
        </section>
      )}

      {canManageMembers && sentInvitations.length > 0 && (
        <section className="table-card" aria-label="Organization invitations">
          <div className="table-scroll">
            <table className="data-table">
              <thead>
                <tr>
                  <th>Invited Email</th>
                  <th>Role</th>
                  <th>Status</th>
                  <th>Expires</th>
                  <th>Actions</th>
                </tr>
              </thead>
              <tbody>
                {sentInvitations.map((invitation) => (
                  <tr key={invitation.id}>
                    <td className="data-table__url mono-wrap">
                      {invitation.invitedEmail}
                    </td>
                    <td>
                      <span
                        className={`role-badge role-badge--${invitation.role.toLowerCase()}`}
                      >
                        {invitation.role}
                      </span>
                    </td>
                    <td>{invitation.status}</td>
                    <td className="data-table__timestamp">
                      {formatTimestamp(invitation.expiresAt)}
                    </td>
                    <td>
                      {invitation.status === 'PENDING' &&
                      (isOwner || invitation.role !== 'OWNER') ? (
                        <button
                          type="button"
                          className="btn btn--danger-ghost btn--sm"
                          onClick={() => void handleRevokeInvitation(invitation)}
                        >
                          Revoke
                        </button>
                      ) : (
                        <span className="form-hint">—</span>
                      )}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </section>
      )}

      <section className="detail-card" aria-labelledby="accept-invitation-heading">
        <div className="detail-card__header">
          <div>
            <h2
              id="accept-invitation-heading"
              className="detail-card__section-title"
            >
              Accept Organization Invitation
            </h2>
            <p className="detail-card__subtitle">
              Paste a single-use invitation token addressed to your account
              email to join another organization.
            </p>
          </div>
        </div>

        <form
          className="invite-form"
          onSubmit={handleAcceptInvitationSubmit}
          noValidate
        >
          <div className="form-field invite-form__email">
            <label className="form-label" htmlFor="accept-invitation-token">
              Invitation Token
            </label>
            <input
              id="accept-invitation-token"
              type="text"
              className="form-input"
              placeholder="hginv_..."
              value={acceptTokenInput}
              onChange={(event) => setAcceptTokenInput(event.target.value)}
              disabled={acceptingInvite}
            />
          </div>
          <div className="invite-form__submit">
            <button
              type="submit"
              className="btn btn--primary"
              disabled={acceptingInvite || !acceptTokenInput.trim()}
            >
              {acceptingInvite ? 'Accepting...' : 'Accept Invitation'}
            </button>
          </div>
        </form>

        {incomingInvitations.length > 0 && (
          <div className="table-scroll">
            <table className="data-table">
              <thead>
                <tr>
                  <th>Organization</th>
                  <th>Role</th>
                  <th>Invited By</th>
                  <th>Expires</th>
                  <th>Action</th>
                </tr>
              </thead>
              <tbody>
                {incomingInvitations.map((inv) => (
                  <tr key={inv.id}>
                    <td className="data-table__name">{inv.organizationName}</td>
                    <td>
                      <span
                        className={`role-badge role-badge--${inv.role.toLowerCase()}`}
                      >
                        {inv.role}
                      </span>
                    </td>
                    <td className="mono-wrap">{inv.invitedByEmail}</td>
                    <td className="data-table__timestamp">
                      {formatTimestamp(inv.expiresAt)}
                    </td>
                    <td>
                      <button
                        type="button"
                        className="btn btn--danger-ghost btn--sm"
                        onClick={() => void handleDeclineIncoming(inv)}
                      >
                        Decline
                      </button>
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </section>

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

      {createdInvitation && (
        <Modal
          title="Invitation Created — Share Token Once"
          onClose={() => setCreatedInvitation(null)}
        >
          <div className="secret-dialog">
            <div className="form-alert form-alert--warning" role="status">
              <strong>Share this single-use invitation token securely.</strong>{' '}
              Only a cryptographic hash is stored on the server; this token
              cannot be retrieved again after closing this dialog.
            </div>
            <dl className="secret-meta">
              <div className="secret-meta__row">
                <dt>Invited Email</dt>
                <dd className="mono-wrap">{createdInvitation.invitedEmail}</dd>
              </div>
              <div className="secret-meta__row">
                <dt>Role</dt>
                <dd>{createdInvitation.role}</dd>
              </div>
              <div className="secret-meta__row">
                <dt>Expires</dt>
                <dd>{formatTimestamp(createdInvitation.expiresAt)}</dd>
              </div>
            </dl>
            <div className="secret-box">
              <span className="secret-box__label">Invitation Token</span>
              <div className="secret-box__value-row">
                <code className="secret-box__code">
                  {createdInvitation.invitationToken}
                </code>
                <button
                  type="button"
                  className="btn btn--secondary"
                  onClick={() =>
                    void handleCopyInvitationToken(
                      createdInvitation.invitationToken,
                    )
                  }
                >
                  {tokenCopied ? 'Copied!' : 'Copy Token'}
                </button>
              </div>
            </div>
            <div className="modal-actions">
              <button
                type="button"
                className="btn btn--primary"
                onClick={() => setCreatedInvitation(null)}
              >
                Done
              </button>
            </div>
          </div>
        </Modal>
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
