import { useEffect, useRef, useState } from 'react'
import type { CreateWebhookEndpointResponse } from '../types/WebhookEndpoint'
import { Modal } from './Modal'

export type SigningSecretModalProps = {
  endpoint: CreateWebhookEndpointResponse
  mode?: 'created' | 'rotated'
  onClose: () => void
}

export function SigningSecretModal({
  endpoint,
  mode = 'created',
  onClose,
}: SigningSecretModalProps) {
  const [copied, setCopied] = useState(false)
  const [copyError, setCopyError] = useState<string | null>(null)
  const resetTimerRef = useRef<number | null>(null)

  useEffect(() => {
    return () => {
      if (resetTimerRef.current !== null) {
        window.clearTimeout(resetTimerRef.current)
      }
    }
  }, [])

  async function handleCopySecret() {
    setCopyError(null)
    if (!navigator.clipboard?.writeText) {
      setCopyError('Clipboard access is unavailable. Please select and copy the secret manually.')
      return
    }

    try {
      await navigator.clipboard.writeText(endpoint.signingSecret)
      setCopied(true)
      if (resetTimerRef.current !== null) {
        window.clearTimeout(resetTimerRef.current)
      }
      resetTimerRef.current = window.setTimeout(() => {
        setCopied(false)
      }, 2500)
    } catch {
      setCopyError('Failed to copy automatically. Please select and copy the secret manually.')
    }
  }

  const modalTitle =
    mode === 'rotated'
      ? 'Signing Secret Rotated — Save New Secret'
      : 'Endpoint Created — Save Signing Secret'

  return (
    <Modal title={modalTitle} onClose={onClose}>
      <div className="secret-dialog">
        <div className="form-alert form-alert--warning" role="status">
          <strong>Save this signing secret now.</strong>{' '}
          {mode === 'rotated'
            ? 'The previous signing secret has been revoked immediately. This new secret is displayed only once and cannot be retrieved again after closing this dialog.'
            : 'It is displayed only once and cannot be retrieved again after you close this dialog.'}
        </div>

        <dl className="secret-meta">
          <div className="secret-meta__row">
            <dt>Endpoint</dt>
            <dd>
              #{endpoint.id} · {endpoint.name}
            </dd>
          </div>
          <div className="secret-meta__row">
            <dt>Destination URL</dt>
            <dd className="mono-wrap">{endpoint.targetUrl}</dd>
          </div>
        </dl>

        <div className="secret-box">
          <span className="secret-box__label">Signing Secret</span>
          <div className="secret-box__value-row">
            <code className="secret-box__code">{endpoint.signingSecret}</code>
            <button
              type="button"
              className="btn btn--secondary"
              onClick={handleCopySecret}
            >
              {copied ? 'Copied!' : 'Copy Secret'}
            </button>
          </div>
          {copyError && <p className="form-error">{copyError}</p>}
        </div>

        <div className="modal-actions">
          <button type="button" className="btn btn--primary" onClick={onClose}>
            I Have Saved This Secret
          </button>
        </div>
      </div>
    </Modal>
  )
}
