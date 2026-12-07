import { useState } from 'react'
import { matchPath, Outlet, useLocation } from 'react-router-dom'
import { useOrganization } from '../hooks/useOrganization'
import { DASHBOARD_NAV_ITEMS } from '../types/navigation'
import { OrganizationSwitcher } from './OrganizationSwitcher'
import { Sidebar } from './Sidebar'

const EVENT_DETAILS_HEADER = {
  title: 'Event Details',
  description:
    'Inspect webhook event metadata, destination endpoint details, and original JSON payload.',
}

export function DashboardLayout() {
  const [sidebarOpen, setSidebarOpen] = useState(false)
  const { activeOrganizationId } = useOrganization()
  const location = useLocation()

  const activeRoute = matchPath('/events/:id', location.pathname)
    ? EVENT_DETAILS_HEADER
    : (DASHBOARD_NAV_ITEMS.find((item) => item.path === location.pathname) ??
      DASHBOARD_NAV_ITEMS[0])

  return (
    <div className="dashboard-shell">
      <Sidebar
        items={DASHBOARD_NAV_ITEMS}
        isOpen={sidebarOpen}
        onClose={() => setSidebarOpen(false)}
      />

      <div className="dashboard-workspace">
        <header className="topbar">
          <div className="topbar__inner">
            <div className="topbar__left">
              <button
                type="button"
                className="topbar__menu-btn"
                onClick={() => setSidebarOpen((open) => !open)}
                aria-label="Toggle navigation menu"
                aria-expanded={sidebarOpen}
              >
                <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" aria-hidden="true">
                  <path d="M4 6h16M4 12h16M4 18h16" />
                </svg>
              </button>

              <div>
                <h1 className="topbar__title">{activeRoute.title}</h1>
                <p className="topbar__description">{activeRoute.description}</p>
              </div>
            </div>

            <div className="topbar__right">
              <OrganizationSwitcher />
            </div>
          </div>
        </header>

        <main className="dashboard-content">
          <Outlet key={activeOrganizationId ?? 'no-org'} />
        </main>
      </div>
    </div>
  )
}
