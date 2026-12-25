import { useState, type FormEvent } from 'react';
import { login, signup } from '../api/client';
import { ApiError, type AuthResponse } from '../types/auth';

type AuthMode = 'login' | 'signup';

interface AuthFormProps {
  onAuthenticated: (auth: AuthResponse) => void;
}

export function AuthForm({ onAuthenticated }: AuthFormProps) {
  const [mode, setMode] = useState<AuthMode>('login');
  const [name, setName] = useState('');
  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [fieldErrors, setFieldErrors] = useState<Record<string, string>>({});

  function switchMode(next: AuthMode) {
    setMode(next);
    setError(null);
    setFieldErrors({});
  }

  async function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setError(null);
    setFieldErrors({});
    setLoading(true);

    try {
      const result =
        mode === 'signup'
          ? await signup({ email: email.trim(), password, name: name.trim() })
          : await login({ email: email.trim(), password });

      onAuthenticated(result);
    } catch (err) {
      if (err instanceof ApiError) {
        setError(err.message);
        if (err.fields) {
          setFieldErrors(err.fields);
        }
      } else {
        setError('Unable to reach the server. Please try again.');
      }
    } finally {
      setLoading(false);
    }
  }

  return (
    <section
      aria-label={mode === 'login' ? 'Log in to Krikbuzz Live' : 'Create a Krikbuzz Live account'}
      className="w-full max-w-md rounded-2xl border border-slate-800 bg-slate-900/90 p-5 shadow-2xl sm:p-8"
    >
      <header className="text-center">
        <h2
          id="auth-dialog-title"
          className="text-2xl font-bold tracking-tight text-white sm:text-3xl"
        >
          Krikbuzz Live
        </h2>
        <p className="mt-1.5 text-sm text-slate-400">
          {mode === 'login'
            ? 'Sign in to follow the match centre'
            : 'Create your fan account to get started'}
        </p>
      </header>

      <div
        role="tablist"
        aria-label="Authentication mode"
        onKeyDown={(e) => {
          if (e.key === 'ArrowRight' || e.key === 'ArrowLeft') {
            e.preventDefault();
            switchMode(mode === 'login' ? 'signup' : 'login');
          }
        }}
        className="mt-6 grid grid-cols-2 rounded-xl bg-slate-950 p-1 ring-1 ring-slate-800"
      >
        <button
          type="button"
          role="tab"
          id="auth-tab-login"
          aria-selected={mode === 'login'}
          aria-controls="auth-form-panel"
          tabIndex={mode === 'login' ? 0 : -1}
          onClick={() => switchMode('login')}
          className={`rounded-lg py-2.5 text-sm font-medium transition ${
            mode === 'login'
              ? 'bg-emerald-500 text-slate-950 shadow'
              : 'text-slate-300 hover:text-white'
          }`}
        >
          Log in
        </button>
        <button
          type="button"
          role="tab"
          id="auth-tab-signup"
          aria-selected={mode === 'signup'}
          aria-controls="auth-form-panel"
          tabIndex={mode === 'signup' ? 0 : -1}
          onClick={() => switchMode('signup')}
          className={`rounded-lg py-2.5 text-sm font-medium transition ${
            mode === 'signup'
              ? 'bg-emerald-500 text-slate-950 shadow'
              : 'text-slate-300 hover:text-white'
          }`}
        >
          Sign up
        </button>
      </div>

      {error && (
        <div
          role="alert"
          aria-live="assertive"
          className="mt-5 rounded-xl border border-rose-500/40 bg-rose-500/10 px-4 py-3 text-sm text-rose-200"
        >
          {error}
        </div>
      )}

      <form
        id="auth-form-panel"
        role="tabpanel"
        aria-labelledby={mode === 'login' ? 'auth-tab-login' : 'auth-tab-signup'}
        onSubmit={handleSubmit}
        className="mt-6 space-y-4"
        noValidate
      >
        {mode === 'signup' && (
          <div>
            <label htmlFor="auth-name" className="block text-sm font-medium text-slate-200">
              Full name
            </label>
            <input
              id="auth-name"
              name="name"
              type="text"
              autoComplete="name"
              required
              maxLength={100}
              value={name}
              onChange={(e) => setName(e.target.value)}
              placeholder="Virat Sharma"
              aria-invalid={Boolean(fieldErrors.name)}
              aria-describedby={fieldErrors.name ? 'auth-name-error' : undefined}
              className="mt-1.5 w-full rounded-xl border border-slate-700 bg-slate-950 px-3.5 py-2.5 text-base text-white placeholder-slate-500 outline-none transition focus:border-emerald-500 focus:ring-2 focus:ring-emerald-500/25 sm:text-sm"
            />
            {fieldErrors.name && (
              <p id="auth-name-error" className="mt-1.5 text-xs text-rose-300">
                {fieldErrors.name}
              </p>
            )}
          </div>
        )}

        <div>
          <label htmlFor="auth-email" className="block text-sm font-medium text-slate-200">
            Email address
          </label>
          <input
            id="auth-email"
            name="email"
            type="email"
            autoComplete="email"
            required
            value={email}
            onChange={(e) => setEmail(e.target.value)}
            placeholder="you@example.com"
            aria-invalid={Boolean(fieldErrors.email)}
            aria-describedby={fieldErrors.email ? 'auth-email-error' : undefined}
            className="mt-1.5 w-full rounded-xl border border-slate-700 bg-slate-950 px-3.5 py-2.5 text-base text-white placeholder-slate-500 outline-none transition focus:border-emerald-500 focus:ring-2 focus:ring-emerald-500/25 sm:text-sm"
          />
          {fieldErrors.email && (
            <p id="auth-email-error" className="mt-1.5 text-xs text-rose-300">
              {fieldErrors.email}
            </p>
          )}
        </div>

        <div>
          <label htmlFor="auth-password" className="block text-sm font-medium text-slate-200">
            Password
          </label>
          <input
            id="auth-password"
            name="password"
            type="password"
            autoComplete={mode === 'signup' ? 'new-password' : 'current-password'}
            required
            minLength={mode === 'signup' ? 8 : undefined}
            maxLength={72}
            value={password}
            onChange={(e) => setPassword(e.target.value)}
            placeholder={mode === 'signup' ? 'At least 8 characters' : 'Enter your password'}
            aria-invalid={Boolean(fieldErrors.password)}
            aria-describedby={fieldErrors.password ? 'auth-password-error' : undefined}
            className="mt-1.5 w-full rounded-xl border border-slate-700 bg-slate-950 px-3.5 py-2.5 text-base text-white placeholder-slate-500 outline-none transition focus:border-emerald-500 focus:ring-2 focus:ring-emerald-500/25 sm:text-sm"
          />
          {fieldErrors.password && (
            <p id="auth-password-error" className="mt-1.5 text-xs text-rose-300">
              {fieldErrors.password}
            </p>
          )}
        </div>

        <button
          type="submit"
          disabled={loading}
          className="mt-2 flex w-full items-center justify-center gap-2 rounded-xl bg-emerald-500 px-4 py-3 text-sm font-semibold text-slate-950 transition hover:bg-emerald-400 focus:outline-none focus:ring-2 focus:ring-emerald-400/60 disabled:cursor-not-allowed disabled:opacity-60"
        >
          {loading && (
            <span
              aria-hidden="true"
              className="h-4 w-4 animate-spin rounded-full border-2 border-slate-950/30 border-t-slate-950"
            />
          )}
          {loading
            ? mode === 'signup'
              ? 'Creating account…'
              : 'Signing in…'
            : mode === 'signup'
              ? 'Create account'
              : 'Log in'}
        </button>
      </form>

      <p className="mt-5 text-center text-xs text-slate-400">
        {mode === 'login' ? (
          <>
            New to Krikbuzz Live?{' '}
            <button
              type="button"
              onClick={() => switchMode('signup')}
              className="font-medium text-emerald-400 hover:text-emerald-300"
            >
              Sign up
            </button>
          </>
        ) : (
          <>
            Already have an account?{' '}
            <button
              type="button"
              onClick={() => switchMode('login')}
              className="font-medium text-emerald-400 hover:text-emerald-300"
            >
              Log in
            </button>
          </>
        )}
      </p>
    </section>
  );
}
