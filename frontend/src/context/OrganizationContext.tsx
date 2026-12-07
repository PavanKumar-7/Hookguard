import {
  useCallback,
  useEffect,
  useMemo,
  useState,
  type ReactNode,
} from 'react'
import * as organizationsApi from '../api/organizationsApi'
import { useAuth } from '../hooks/useAuth'
import type { UserOrganization } from '../types/Auth'
import { OrganizationContext } from './OrganizationContextValue'

function getStorageKey(userId: number): string {
  return `hookguard_active_org_id:${userId}`
}

function readStoredOrgId(userId: number): number | null {
  try {
    const raw = window.localStorage.getItem(getStorageKey(userId))
    if (!raw || !/^[1-9]\d*$/.test(raw)) {
      return null
    }
    return Number(raw)
  } catch {
    return null
  }
}

function writeStoredOrgId(userId: number, organizationId: number | null): void {
  try {
    const key = getStorageKey(userId)
    if (organizationId === null) {
      window.localStorage.removeItem(key)
    } else {
      window.localStorage.setItem(key, String(organizationId))
    }
  } catch {
    // Ignore storage unavailability
  }
}

function resolveValidOrgId(
  organizations: UserOrganization[],
  preferredIds: Array<number | null>,
): number | null {
  if (organizations.length === 0) {
    return null
  }
  for (const candidate of preferredIds) {
    if (
      candidate !== null &&
      organizations.some((org) => org.id === candidate)
    ) {
      return candidate
    }
  }
  return organizations[0].id
}

export function OrganizationProvider({ children }: { children: ReactNode }) {
  const { user, isAuthenticated, updateUserOrganizations } = useAuth()
  const [selectedByUser, setSelectedByUser] = useState<{
    userId: number
    organizationId: number | null
  } | null>(null)
  const [loading, setLoading] = useState(false)
  const [error, setError] = useState<string | null>(null)

  const organizations = useMemo(
    () => (isAuthenticated && user ? user.organizations : []),
    [isAuthenticated, user],
  )

  const activeOrganizationId = useMemo(() => {
    if (!isAuthenticated || !user) {
      return null
    }
    const stateCandidate =
      selectedByUser && selectedByUser.userId === user.id
        ? selectedByUser.organizationId
        : null
    const storedCandidate = readStoredOrgId(user.id)
    return resolveValidOrgId(organizations, [stateCandidate, storedCandidate])
  }, [isAuthenticated, user, organizations, selectedByUser])

  useEffect(() => {
    if (!isAuthenticated || !user) {
      return
    }
    writeStoredOrgId(user.id, activeOrganizationId)
  }, [isAuthenticated, user, activeOrganizationId])

  const activeOrganization = useMemo(
    () =>
      activeOrganizationId === null
        ? null
        : (organizations.find((org) => org.id === activeOrganizationId) ??
          null),
    [organizations, activeOrganizationId],
  )

  const selectOrganization = useCallback(
    (organizationId: number) => {
      if (!user) {
        return
      }
      if (!organizations.some((org) => org.id === organizationId)) {
        return
      }
      setSelectedByUser({ userId: user.id, organizationId })
      writeStoredOrgId(user.id, organizationId)
      setError(null)
    },
    [user, organizations],
  )

  const refreshOrganizations = useCallback(async (): Promise<
    UserOrganization[]
  > => {
    if (!isAuthenticated || !user) {
      return []
    }
    setLoading(true)
    setError(null)
    try {
      const latest = await organizationsApi.fetchUserOrganizations()
      updateUserOrganizations(latest)
      const currentChoice =
        selectedByUser && selectedByUser.userId === user.id
          ? selectedByUser.organizationId
          : readStoredOrgId(user.id)
      const nextId = resolveValidOrgId(latest, [currentChoice])
      setSelectedByUser({ userId: user.id, organizationId: nextId })
      writeStoredOrgId(user.id, nextId)
      return latest
    } catch (err) {
      const message =
        err instanceof Error ? err.message : 'Failed to refresh organizations.'
      setError(message)
      throw err
    } finally {
      setLoading(false)
    }
  }, [isAuthenticated, user, selectedByUser, updateUserOrganizations])

  const createOrganization = useCallback(
    async (name: string): Promise<UserOrganization> => {
      if (!user) {
        throw new Error('Authentication required.')
      }
      const created = await organizationsApi.createOrganization({ name })
      const updated = await organizationsApi
        .fetchUserOrganizations()
        .catch(() => [...organizations, created])
      updateUserOrganizations(updated)
      setSelectedByUser({ userId: user.id, organizationId: created.id })
      writeStoredOrgId(user.id, created.id)
      setError(null)
      return created
    },
    [user, organizations, updateUserOrganizations],
  )

  const deleteOrganization = useCallback(
    async (organizationId: number): Promise<void> => {
      if (!user) {
        throw new Error('Authentication required.')
      }
      await organizationsApi.deleteOrganization(organizationId)
      const remaining = await organizationsApi
        .fetchUserOrganizations()
        .catch(() => organizations.filter((org) => org.id !== organizationId))
      updateUserOrganizations(remaining)
      const nextId = resolveValidOrgId(remaining, [
        organizationId === activeOrganizationId ? null : activeOrganizationId,
      ])
      setSelectedByUser({ userId: user.id, organizationId: nextId })
      writeStoredOrgId(user.id, nextId)
      setError(null)
    },
    [user, organizations, activeOrganizationId, updateUserOrganizations],
  )

  const value = useMemo(
    () => ({
      organizations,
      activeOrganization,
      activeOrganizationId,
      activeRole: activeOrganization?.role ?? null,
      loading,
      error,
      selectOrganization,
      refreshOrganizations,
      createOrganization,
      deleteOrganization,
    }),
    [
      organizations,
      activeOrganization,
      activeOrganizationId,
      loading,
      error,
      selectOrganization,
      refreshOrganizations,
      createOrganization,
      deleteOrganization,
    ],
  )

  return (
    <OrganizationContext.Provider value={value}>
      {children}
    </OrganizationContext.Provider>
  )
}
