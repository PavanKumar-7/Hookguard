import { useState, type FormEvent } from 'react'
import { Link, Navigate, useLocation, useNavigate } from 'react-router-dom'
import { ApiRequestError } from '../api/apiError'
import { useAuth } from '../hooks/useAuth'

type LocationState = {
  from?: {
    pathname?: string
    search?: string
  }
  notice?: string
}

function getRedirectTarget(state: LocationState | null): string {
  const pathname = state?.from?.pathname
  if (!pathname || pathname === '/login' || pathname === '/register') {
    return '/'
  }
  const search = state?.from?.search ?? ''
  return `${pathname}${search}`
}

export function LoginPage() {
  const { status, isAuthenticated, login } = useAuth()
  const navigate = useNavigate()
  const location = useLocation()
  const locationState = (location.state as LocationState | null) ?? null

  const [email, setEmail] = useState('')
  const [password, setPassword] = useState('')
  const [emailError, setEmailError] = useState<string | null>(null)
  const [passwordError, setPasswordError] = useState<string | null>(null)
  const [submitError, setSubmitError] = useState<string | null>(null)
  const [submitting, setSubmitting] = useState(false)

  if (status === 'loading') {
    return (
      <div className="auth-shell">
        <section className="status-panel auth-loading" aria-live="polite">
          <p className="status-panel__text">Checking authentication status...</p>
        </section>
      </div>
    )
  }

  if (isAuthenticated) {
    return <Navigate to={getRedirectTarget(locationState)} replace />
  }

  async function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()

    const trimmedEmail = email.trim()
    let nextEmailError: string | null = null
    let nextPasswordError: string | null = null

    if (!trimmedEmail) {
      nextEmailError = 'Email is required.'
    } else if (!/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(trimmedEmail)) {
      nextEmailError = 'Enter a valid email address.'
    }

    if (!password) {
      nextPasswordError = 'Password is required.'
    }

    setEmailError(nextEmailError)
    setPasswordError(nextPasswordError)
    setSubmitError(null)

    if (nextEmailError || nextPasswordError) {
      return
    }

    setSubmitting(true)
    try {
      await login({
        email: trimmedEmail,
        password,
      })
      navigate(getRedirectTarget(locationState), { replace: true })
    } catch (err) {
      if (err instanceof ApiRequestError) {
        if (err.status === 401) {
          setSubmitError('Invalid email or password.')
        } else if (err.status === 403) {
          setSubmitError(
            'Security verification failed. Refresh the page and try again.',
          )
        } else {
          setSubmitError(err.message)
        }
      } else {
        setSubmitError(
          err instanceof Error
            ? err.message
            : 'Unable to sign in. Check your network connection and try again.',
        )
      }
    } finally {
      setSubmitting(false)
    }
  }

  return (
    <div className="auth-shell">
      <div className="auth-card">
        <div className="auth-brand">
          <div className="sidebar__logo" aria-hidden="true">
            <svg
              viewBox="0 0 24 24"
              fill="none"
              stroke="currentColor"
              strokeWidth="2"
            >
              <path d="M12 3 4 6.5v5.2c0 4.9 3.4 9.3 8 10.3 4.6-1 8-5.4 8-10.3V6.5L12 3Z" />
              <path d="m9 12 2 2 4-4" />
            </svg>
          </div>
          <div>
            <span className="sidebar__brand-name">HookGuard</span>
            <span className="sidebar__brand-tag">Multi-Tenant Webhook Gateway</span>
          </div>
        </div>

        <h1 className="auth-title">Sign in to your account</h1>
        <p className="auth-subtitle">
          Access your organization endpoints, events, delivery logs, and team controls.
        </p>

        {locationState?.notice && !submitError && (
          <div className="notification-banner notification-banner--success auth-alert">
            <div className="notification-banner__content">
              <p className="notification-banner__message">{locationState.notice}</p>
            </div>
          </div>
        )}

        {submitError && (
          <div className="form-alert form-alert--error auth-alert" role="alert">
            {submitError}
          </div>
        )}

        <form className="endpoint-form" onSubmit={handleSubmit} noValidate>
          <div className="form-field">
            <label className="form-label" htmlFor="login-email">
              Email
            </label>
            <input
              id="login-email"
              type="email"
              autoComplete="email"
              className={`form-input ${emailError ? 'form-input--error' : ''}`}
              placeholder="you@company.com"
              value={email}
              onChange={(event) => {
                setEmail(event.target.value)
                if (emailError) {
                  setEmailError(null)
                }
              }}
              disabled={submitting}
              autoFocus
            />
            {emailError && <p className="form-error">{emailError}</p>}
          </div>

          <div className="form-field">
            <label className="form-label" htmlFor="login-password">
              Password
            </label>
            <input
              id="login-password"
              type="password"
              autoComplete="current-password"
              className={`form-input ${passwordError ? 'form-input--error' : ''}`}
              placeholder="Enter your password"
              value={password}
              onChange={(event) => {
                setPassword(event.target.value)
                if (passwordError) {
                  setPasswordError(null)
                }
              }}
              disabled={submitting}
            />
            {passwordError && <p className="form-error">{passwordError}</p>}
          </div>

          <button
            type="submit"
            className="btn btn--primary auth-submit"
            disabled={submitting}
          >
            {submitting ? 'Signing in...' : 'Sign In'}
          </button>
        </form>

        <p className="auth-footer">
          Don&apos;t have an account yet?{' '}
          <Link to="/register" className="event-row-link">
            Create an account
          </Link>
        </p>
      </div>
    </div>
  )
}
