import { useState, type ChangeEvent } from 'react'
import { useOrganization } from '../hooks/useOrganization'
import { CreateOrganizationModal } from './CreateOrganizationModal'

export function OrganizationSwitcher() {
  const {
    organizations,
    activeOrganization,
    activeOrganizationId,
    selectOrganization,
  } = useOrganization()
  const [isCreateOpen, setIsCreateOpen] = useState(false)

  function handleChange(event: ChangeEvent<HTMLSelectElement>) {
    const nextId = Number(event.target.value)
    if (Number.isInteger(nextId) && nextId > 0) {
      selectOrganization(nextId)
    }
  }

  return (
    <div className="org-switcher">
      <div className="org-switcher__control">
        <label className="org-switcher__label" htmlFor="org-switcher-select">
          Organization
        </label>
        <div className="org-switcher__row">
          {organizations.length > 0 ? (
            <>
              <select
                id="org-switcher-select"
                className="form-select org-switcher__select"
                value={
                  activeOrganizationId !== null
                    ? String(activeOrganizationId)
                    : ''
                }
                onChange={handleChange}
                aria-label="Active organization"
              >
                {organizations.map((org) => (
                  <option key={org.id} value={String(org.id)}>
                    {org.name} ({org.role})
                  </option>
                ))}
              </select>
              {activeOrganization && (
                <span
                  className={`role-badge role-badge--${activeOrganization.role.toLowerCase()}`}
                >
                  {activeOrganization.role}
                </span>
              )}
            </>
          ) : (
            <span className="org-switcher__empty">No organization</span>
          )}

          <button
            type="button"
            className="btn btn--secondary org-switcher__new-btn"
            onClick={() => setIsCreateOpen(true)}
          >
            + New Org
          </button>
        </div>
      </div>

      {isCreateOpen && (
        <CreateOrganizationModal onClose={() => setIsCreateOpen(false)} />
      )}
    </div>
  )
}
