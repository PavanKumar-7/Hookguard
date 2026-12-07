import { useState, type FormEvent } from 'react'
import { Link, Navigate, useNavigate } from 'react-router-dom'
import { ApiRequestError } from '../api/apiError'
import * as authApi from '../api/authApi'
import { useAuth } from '../hooks/useAuth'

const MIN_PASSWORD_LENGTH = 8
const MAX_BCRYPT_PASSWORD_BYTES = 72
const MAX_FIELD_LENGTH = 255

export function RegisterPage() {
  const { status, isAuthenticated, login } = useAuth()
  const navigate = useNavigate()

  const [name, setName] = useState('')
  const [email, setEmail] = useState('')
  const [password, setPassword] = useState('')
  const [organizationName, setOrganizationName] = useState('')

  const [nameError, setNameError] = useState<string | null>(null)
  const [emailError, setEmailError] = useState<string | null>(null)
  const [passwordError, setPasswordError] = useState<string | null>(null)
  const [orgNameError, setOrgNameError] = useState<string | null>(null)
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
    return <Navigate to="/" replace />
  }

  async function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()

    const trimmedName = name.trim()
    const trimmedEmail = email.trim()
    const trimmedOrgName = organizationName.trim()

    let nextNameError: string | null = null
    let nextEmailError: string | null = null
    let nextPasswordError: string | null = null
    let nextOrgNameError: string | null = null

    if (!trimmedName) {
      nextNameError = 'Full name is required.'
    } else if (trimmedName.length > MAX_FIELD_LENGTH) {
      nextNameError = `Name must not exceed ${MAX_FIELD_LENGTH} characters.`
    }

    if (!trimmedEmail) {
      nextEmailError = 'Email is required.'
    } else if (!/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(trimmedEmail)) {
      nextEmailError = 'Enter a valid email address.'
    } else if (trimmedEmail.length > MAX_FIELD_LENGTH) {
      nextEmailError = `Email must not exceed ${MAX_FIELD_LENGTH} characters.`
    }

    if (!password) {
      nextPasswordError = 'Password is required.'
    } else if (password.length < MIN_PASSWORD_LENGTH) {
      nextPasswordError = `Password must be at least ${MIN_PASSWORD_LENGTH} characters.`
    } else if (new TextEncoder().encode(password).length > MAX_BCRYPT_PASSWORD_BYTES) {
      nextPasswordError = `Password must not exceed ${MAX_BCRYPT_PASSWORD_BYTES} UTF-8 bytes.`
    }

    if (trimmedOrgName.length > MAX_FIELD_LENGTH) {
      nextOrgNameError = `Organization name must not exceed ${MAX_FIELD_LENGTH} characters.`
    }

    setNameError(nextNameError)
    setEmailError(nextEmailError)
    setPasswordError(nextPasswordError)
    setOrgNameError(nextOrgNameError)
    setSubmitError(null)

    if (nextNameError || nextEmailError || nextPasswordError || nextOrgNameError) {
      return
    }

    setSubmitting(true)
    try {
      await authApi.register({
        name: trimmedName,
        email: trimmedEmail,
        password,
        organizationName: trimmedOrgName || undefined,
      })

      try {
        await login({
          email: trimmedEmail,
          password,
        })
        navigate('/', { replace: true })
      } catch {
        navigate('/login', {
          replace: true,
          state: {
            notice: 'Account created successfully. Please sign in to continue.',
          },
        })
      }
    } catch (err) {
      if (err instanceof ApiRequestError) {
        if (err.status === 409) {
          setSubmitError('An account with this email already exists.')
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
            : 'Unable to create account. Check your network connection and try again.',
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

        <h1 className="auth-title">Create your HookGuard account</h1>
        <p className="auth-subtitle">
          Your personal organization is provisioned automatically when you sign up.
        </p>

        {submitError && (
          <div className="form-alert form-alert--error auth-alert" role="alert">
            {submitError}
          </div>
        )}

        <form className="endpoint-form" onSubmit={handleSubmit} noValidate>
          <div className="form-field">
            <label className="form-label" htmlFor="register-name">
              Full Name
            </label>
            <input
              id="register-name"
              type="text"
              autoComplete="name"
              className={`form-input ${nameError ? 'form-input--error' : ''}`}
              placeholder="Jane Doe"
              value={name}
              onChange={(event) => {
                setName(event.target.value)
                if (nameError) {
                  setNameError(null)
                }
              }}
              disabled={submitting}
              autoFocus
            />
            {nameError && <p className="form-error">{nameError}</p>}
          </div>

          <div className="form-field">
            <label className="form-label" htmlFor="register-email">
              Work Email
            </label>
            <input
              id="register-email"
              type="email"
              autoComplete="email"
              className={`form-input ${emailError ? 'form-input--error' : ''}`}
              placeholder="jane@company.com"
              value={email}
              onChange={(event) => {
                setEmail(event.target.value)
                if (emailError) {
                  setEmailError(null)
                }
              }}
              disabled={submitting}
            />
            {emailError && <p className="form-error">{emailError}</p>}
          </div>

          <div className="form-field">
            <label className="form-label" htmlFor="register-password">
              Password
            </label>
            <input
              id="register-password"
              type="password"
              autoComplete="new-password"
              className={`form-input ${passwordError ? 'form-input--error' : ''}`}
              placeholder="At least 8 characters"
              value={password}
              onChange={(event) => {
                setPassword(event.target.value)
                if (passwordError) {
                  setPasswordError(null)
                }
              }}
              disabled={submitting}
            />
            {passwordError ? (
              <p className="form-error">{passwordError}</p>
            ) : (
              <p className="form-hint">
                Minimum 8 characters, maximum 72 UTF-8 bytes.
              </p>
            )}
          </div>

          <div className="form-field">
            <label className="form-label" htmlFor="register-org-name">
              Organization Name <span className="form-optional">(Optional)</span>
            </label>
            <input
              id="register-org-name"
              type="text"
              className={`form-input ${orgNameError ? 'form-input--error' : ''}`}
              placeholder="Acme Corp"
              value={organizationName}
              onChange={(event) => {
                setOrganizationName(event.target.value)
                if (orgNameError) {
                  setOrgNameError(null)
                }
              }}
              disabled={submitting}
            />
            {orgNameError && <p className="form-error">{orgNameError}</p>}
          </div>

          <button
            type="submit"
            className="btn btn--primary auth-submit"
            disabled={submitting}
          >
            {submitting ? 'Creating account...' : 'Create Account'}
          </button>
        </form>

        <p className="auth-footer">
          Already have an account?{' '}
          <Link to="/login" className="event-row-link">
            Sign in
          </Link>
        </p>
      </div>
    </div>
  )
}
