import type { WebhookEventStatus } from '../types/WebhookEvent'

const STATUS_STYLE_MAP: Record<
  WebhookEventStatus,
  { label: string; className: string }
> = {
  PENDING: { label: 'PENDING', className: 'status-badge--pending' },
  PROCESSING: { label: 'PROCESSING', className: 'status-badge--processing' },
  RETRYING: { label: 'RETRYING', className: 'status-badge--retrying' },
  DELIVERED: { label: 'DELIVERED', className: 'status-badge--delivered' },
  DEAD_LETTER: { label: 'DEAD_LETTER', className: 'status-badge--dead-letter' },
}

export type EventStatusBadgeProps = {
  status: WebhookEventStatus
}

export function EventStatusBadge({ status }: EventStatusBadgeProps) {
  const style = STATUS_STYLE_MAP[status]

  return (
    <span className={`status-badge ${style.className}`}>
      {style.label}
    </span>
  )
}
