import { useState, type FormEvent } from 'react'
import { useOrganization } from '../hooks/useOrganization'
import type { UserOrganization } from '../types/Auth'
import { Modal } from './Modal'

export type CreateOrganizationModalProps = {
  onClose: () => void
  onCreated?: (created: UserOrganization) => void
}

const MAX_ORG_NAME_LENGTH = 255

export function CreateOrganizationModal({
  onClose,
  onCreated,
}: CreateOrganizationModalProps) {
  const { createOrganization } = useOrganization()
  const [name, setName] = useState('')
  const [nameError, setNameError] = useState<string | null>(null)
  const [submitError, setSubmitError] = useState<string | null>(null)
  const [submitting, setSubmitting] = useState(false)

  async function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()

    const trimmed = name.trim()
    if (!trimmed) {
      setNameError('Organization name is required.')
      return
    }
    if (trimmed.length > MAX_ORG_NAME_LENGTH) {
      setNameError(
        `Organization name must not exceed ${MAX_ORG_NAME_LENGTH} characters.`,
      )
      return
    }

    setNameError(null)
    setSubmitError(null)
    setSubmitting(true)
    try {
      const created = await createOrganization(trimmed)
      onCreated?.(created)
      onClose()
    } catch (err) {
      setSubmitError(
        err instanceof Error ? err.message : 'Failed to create organization.',
      )
    } finally {
      setSubmitting(false)
    }
  }

  return (
    <Modal
      title="Create Organization"
      onClose={onClose}
      disableClose={submitting}
    >
      <form className="endpoint-form" onSubmit={handleSubmit} noValidate>
        {submitError && (
          <div className="form-alert form-alert--error" role="alert">
            {submitError}
          </div>
        )}

        <div className="form-field">
          <label className="form-label" htmlFor="new-organization-name">
            Organization Name
          </label>
          <input
            id="new-organization-name"
            type="text"
            className={`form-input ${nameError ? 'form-input--error' : ''}`}
            placeholder="Production Webhooks"
            value={name}
            onChange={(event) => {
              setName(event.target.value)
              if (nameError) {
                setNameError(null)
              }
            }}
            disabled={submitting}
            autoFocus
          />
          {nameError ? (
            <p className="form-error">{nameError}</p>
          ) : (
            <p className="form-hint">
              You will automatically become the OWNER of this organization.
            </p>
          )}
        </div>

        <div className="modal-actions">
          <button
            type="button"
            className="btn btn--ghost"
            onClick={onClose}
            disabled={submitting}
          >
            Cancel
          </button>
          <button
            type="submit"
            className="btn btn--primary"
            disabled={submitting}
          >
            {submitting ? 'Creating...' : 'Create Organization'}
          </button>
        </div>
      </form>
    </Modal>
  )
}
