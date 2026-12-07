export type NavIconKey =
  | 'overview'
  | 'endpoints'
  | 'events'
  | 'attempts'
  | 'organization'

export type NavItem = {
  path: string
  label: string
  title: string
  description: string
  icon: NavIconKey
  end?: boolean
}

export const DASHBOARD_NAV_ITEMS: NavItem[] = [
  {
    path: '/',
    label: 'Overview',
    title: 'Overview',
    description: 'Live webhook ingestion, delivery status, and attempt metrics.',
    icon: 'overview',
    end: true,
  },
  {
    path: '/endpoints',
    label: 'Endpoints',
    title: 'Endpoints',
    description:
      'Manage webhook destinations, active states, and signing secrets.',
    icon: 'endpoints',
  },
  {
    path: '/events',
    label: 'Events',
    title: 'Events',
    description:
      'Inspect incoming webhook events, delivery status, and retry schedules.',
    icon: 'events',
  },
  {
    path: '/attempts',
    label: 'Delivery Attempts',
    title: 'Delivery Attempts',
    description:
      'Review outbound HTTP delivery attempts, response codes, and latencies.',
    icon: 'attempts',
  },
  {
    path: '/organization',
    label: 'Organization & Team',
    title: 'Organization & Team',
    description:
      'Manage organization memberships, roles, and workspace lifecycle.',
    icon: 'organization',
  },
]
