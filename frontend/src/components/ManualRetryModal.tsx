import { Modal } from './Modal'

export type ManualRetryModalProps = {
  eventId: string
  nextAttemptNumber: number
  retrying: boolean
  onCancel: () => void
  onConfirm: () => void
}

export function ManualRetryModal({
  eventId,
  nextAttemptNumber,
  retrying,
  onCancel,
  onConfirm,
}: ManualRetryModalProps) {
  return (
    <Modal
      title="Confirm Manual Retry"
      onClose={onCancel}
      disableClose={retrying}
    >
      <div className="secret-dialog">
        <p className="modal-description">
          Trigger manual delivery for event <code>{eventId}</code>?
        </p>

        <ul className="retry-confirm-list">
          <li>
            This will execute <strong>one additional delivery attempt</strong>{' '}
            (Attempt #{nextAttemptNumber}) immediately.
          </li>
          <li>All existing delivery attempt history will be preserved.</li>
          <li>
            Only <strong>one manual retry</strong> is allowed for this event,
            regardless of whether the destination succeeds or fails.
          </li>
        </ul>

        <div className="modal-actions">
          <button
            type="button"
            className="btn btn--ghost"
            onClick={onCancel}
            disabled={retrying}
          >
            Cancel
          </button>
          <button
            type="button"
            className="btn btn--primary"
            onClick={onConfirm}
            disabled={retrying}
          >
            {retrying ? 'Retrying...' : 'Confirm'}
          </button>
        </div>
      </div>
    </Modal>
  )
}
