const timestampFormatter = new Intl.DateTimeFormat(undefined, {
  dateStyle: 'medium',
  timeStyle: 'short',
})

const timestampWithSecondsFormatter = new Intl.DateTimeFormat(undefined, {
  dateStyle: 'medium',
  timeStyle: 'medium',
})

export function formatTimestamp(
  iso: string | null,
  fallback = '—',
  includeSeconds = false,
): string {
  if (!iso) {
    return fallback
  }
  const date = new Date(iso)
  if (Number.isNaN(date.getTime())) {
    return iso
  }
  return includeSeconds
    ? timestampWithSecondsFormatter.format(date)
    : timestampFormatter.format(date)
}
