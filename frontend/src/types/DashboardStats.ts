export type DashboardStats = {
  totalEvents: number
  pendingEvents: number
  processingEvents: number
  retryingEvents: number
  deliveredEvents: number
  deadLetterEvents: number
  totalAttempts: number
  successfulAttempts: number
  failedAttempts: number
}
