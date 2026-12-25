import { useState } from 'react';
import { AuthForm } from './components/AuthForm';
import { MatchCenter } from './components/MatchCenter';
import type { AuthResponse } from './types/auth';

const STORAGE_KEY = 'krikbuzz_auth';

function loadStoredAuth(): AuthResponse | null {
  try {
    const raw = localStorage.getItem(STORAGE_KEY);
    if (!raw) return null;
    const parsed = JSON.parse(raw) as AuthResponse;
    if (!parsed?.token || !parsed?.user?.email) return null;
    return parsed;
  } catch {
    return null;
  }
}

export default function App() {
  const [auth, setAuth] = useState<AuthResponse | null>(loadStoredAuth);
  const [showAuthModal, setShowAuthModal] = useState(false);

  function handleAuthenticated(nextAuth: AuthResponse) {
    setAuth(nextAuth);
    localStorage.setItem(STORAGE_KEY, JSON.stringify(nextAuth));
    setShowAuthModal(false);
  }

  function handleLogout() {
    setAuth(null);
    localStorage.removeItem(STORAGE_KEY);
  }

  return (
    <div className="min-h-screen bg-slate-950 text-slate-100">
      <header className="sticky top-0 z-20 border-b border-slate-800/80 bg-slate-950/90 backdrop-blur">
        <div className="mx-auto flex w-full max-w-2xl items-center justify-between gap-3 px-4 py-3">
          <div className="flex items-center gap-2 min-w-0">
            <span className="h-2.5 w-2.5 shrink-0 rounded-full bg-emerald-400" aria-hidden="true" />
            <h1 className="truncate text-lg font-extrabold tracking-tight text-white">
              Krikbuzz Live
            </h1>
          </div>

          {auth ? (
            <div className="flex items-center gap-2">
              <span
                className={`hidden rounded-full px-2.5 py-0.5 text-[11px] font-semibold sm:inline-flex ${
                  auth.user.role === 'ADMIN'
                    ? 'bg-amber-500/15 text-amber-300 ring-1 ring-amber-500/30'
                    : 'bg-sky-500/15 text-sky-300 ring-1 ring-sky-500/30'
                }`}
              >
                {auth.user.role}
              </span>
              <span className="max-w-[110px] truncate text-xs text-slate-300 sm:max-w-[160px]">
                {auth.user.name}
              </span>
              <button
                type="button"
                onClick={handleLogout}
                className="rounded-lg border border-slate-700 bg-slate-900 px-2.5 py-1.5 text-xs font-medium text-slate-200 transition hover:bg-slate-800"
              >
                Log out
              </button>
            </div>
          ) : (
            <button
              type="button"
              onClick={() => setShowAuthModal(true)}
              className="rounded-lg bg-emerald-500 px-3.5 py-1.5 text-xs font-semibold text-slate-950 transition hover:bg-emerald-400"
            >
              Sign in
            </button>
          )}
        </div>
      </header>

      <main className="mx-auto w-full max-w-2xl px-4 py-4 sm:py-6">
        <MatchCenter auth={auth} onRequestSignIn={() => setShowAuthModal(true)} />
      </main>

      {showAuthModal && (
        <div
          role="dialog"
          aria-modal="true"
          aria-label="Sign in"
          className="fixed inset-0 z-50 flex items-center justify-center bg-slate-950/80 p-4 backdrop-blur-sm"
        >
          <div className="relative w-full max-w-md">
            <button
              type="button"
              onClick={() => setShowAuthModal(false)}
              aria-label="Close sign in dialog"
              className="absolute right-3 top-3 z-10 rounded-lg border border-slate-700 bg-slate-900 px-2.5 py-1 text-xs font-medium text-slate-300 hover:text-white"
            >
              Close
            </button>
            <AuthForm onAuthenticated={handleAuthenticated} />
          </div>
        </div>
      )}
    </div>
  );
}
