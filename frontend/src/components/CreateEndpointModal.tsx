import { useState, type FormEvent } from 'react'
import { ApiRequestError } from '../api/apiError'
import { createWebhookEndpoint } from '../api/endpointsApi'
import type { CreateWebhookEndpointResponse } from '../types/WebhookEndpoint'
import { Modal } from './Modal'

export type CreateEndpointModalProps = {
  organizationId: number
  onClose: () => void
  onCreated: (created: CreateWebhookEndpointResponse) => void
}

const MAX_FIELD_LENGTH = 255

function hasControlCharacters(value: string): boolean {
  for (let i = 0; i < value.length; i += 1) {
    const code = value.charCodeAt(i)
    if (code <= 0x1f || (code >= 0x7f && code <= 0x9f)) {
      return true
    }
  }
  return false
}

function validateName(rawName: string): string | null {
  const trimmed = rawName.trim()
  if (!trimmed) {
    return 'Endpoint name is required.'
  }
  if (rawName.length > MAX_FIELD_LENGTH || trimmed.length > MAX_FIELD_LENGTH) {
    return `Endpoint name must not exceed ${MAX_FIELD_LENGTH} characters.`
  }
  return null
}

function validateTargetUrl(rawUrl: string): string | null {
  const trimmed = rawUrl.trim()
  if (!trimmed) {
    return 'Destination URL is required.'
  }
  if (rawUrl.length > MAX_FIELD_LENGTH || trimmed.length > MAX_FIELD_LENGTH) {
    return `Destination URL must not exceed ${MAX_FIELD_LENGTH} characters.`
  }
  if (hasControlCharacters(rawUrl)) {
    return 'Destination URL must not contain control characters.'
  }

  let parsed: URL
  try {
    parsed = new URL(trimmed)
  } catch {
    return 'Enter a valid HTTP or HTTPS URL.'
  }

  if (parsed.protocol !== 'http:' && parsed.protocol !== 'https:') {
    return 'Only HTTP and HTTPS URLs are supported.'
  }
  if (parsed.username || parsed.password) {
    return 'Destination URL must not contain embedded credentials.'
  }
  if (!parsed.hostname || parsed.hostname.endsWith('.')) {
    return 'Destination URL must include a valid hostname.'
  }
  if (parsed.port === '0') {
    return 'Destination URL has an invalid port.'
  }

  return null
}

export function CreateEndpointModal({
  organizationId,
  onClose,
  onCreated,
}: CreateEndpointModalProps) {
  const [name, setName] = useState('')
  const [targetUrl, setTargetUrl] = useState('')
  const [nameError, setNameError] = useState<string | null>(null)
  const [urlError, setUrlError] = useState<string | null>(null)
  const [submitError, setSubmitError] = useState<string | null>(null)
  const [submitting, setSubmitting] = useState(false)

  async function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()

    const nextNameError = validateName(name)
    const nextUrlError = validateTargetUrl(targetUrl)
    setNameError(nextNameError)
    setUrlError(nextUrlError)
    setSubmitError(null)

    if (nextNameError || nextUrlError) {
      return
    }

    setSubmitting(true)
    try {
      const created = await createWebhookEndpoint(organizationId, {
        name: name.trim(),
        targetUrl: targetUrl.trim(),
        active: true,
      })
      onCreated(created)
    } catch (err) {
      if (err instanceof ApiRequestError && err.status === 403) {
        setSubmitError(
          'Permission denied (403): only OWNER or ADMIN members can create endpoints.',
        )
      } else {
        const message =
          err instanceof Error
            ? err.message
            : 'Failed to create webhook endpoint.'
        setSubmitError(message)
      }
    } finally {
      setSubmitting(false)
    }
  }

  return (
    <Modal
      title="Create Webhook Endpoint"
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
          <label className="form-label" htmlFor="endpoint-name">
            Endpoint Name
          </label>
          <input
            id="endpoint-name"
            type="text"
            className={`form-input ${nameError ? 'form-input--error' : ''}`}
            placeholder="Orders Listener"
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
          {nameError && <p className="form-error">{nameError}</p>}
        </div>

        <div className="form-field">
          <label className="form-label" htmlFor="endpoint-target-url">
            Destination URL
          </label>
          <input
            id="endpoint-target-url"
            type="url"
            className={`form-input ${urlError ? 'form-input--error' : ''}`}
            placeholder="https://example.com/webhooks/orders"
            value={targetUrl}
            onChange={(event) => {
              setTargetUrl(event.target.value)
              if (urlError) {
                setUrlError(null)
              }
            }}
            disabled={submitting}
          />
          <p className="form-hint">
            Must be an HTTP or HTTPS URL (maximum 255 characters).
          </p>
          {urlError && <p className="form-error">{urlError}</p>}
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
            {submitting ? 'Creating...' : 'Create Endpoint'}
          </button>
        </div>
      </form>
    </Modal>
  )
}
