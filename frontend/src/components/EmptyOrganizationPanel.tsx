import { useState } from 'react'
import { CreateOrganizationModal } from './CreateOrganizationModal'

export function EmptyOrganizationPanel() {
  const [isCreateOpen, setIsCreateOpen] = useState(false)

  return (
    <>
      <section className="status-panel empty-state">
        <h2 className="empty-state__title">No Active Organization</h2>
        <p className="status-panel__text">
          You do not currently belong to any organization. Create a new
          organization to configure webhook endpoints, monitor events, and invite
          team members.
        </p>
        <div className="attempts-guide-actions">
          <button
            type="button"
            className="btn btn--primary"
            onClick={() => setIsCreateOpen(true)}
          >
            Create Organization
          </button>
        </div>
      </section>

      {isCreateOpen && (
        <CreateOrganizationModal onClose={() => setIsCreateOpen(false)} />
      )}
    </>
  )
}
