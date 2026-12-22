import { useCallback, useEffect, useState } from 'react';
import { checkHealth, simulateMatch } from '../api/client';
import { ApiError, type AuthResponse } from '../types/auth';

interface DashboardProps {
  auth: AuthResponse;
  onLogout: () => void;
}

type StatusBox =
  | { kind: 'idle' }
  | { kind: 'loading' }
  | { kind: 'ok'; text: string }
  | { kind: 'error'; text: string };

export function Dashboard({ auth, onLogout }: DashboardProps) {
  const [health, setHealth] = useState<StatusBox>({ kind: 'loading' });
  const [simulate, setSimulate] = useState<StatusBox>({ kind: 'idle' });

  const loadHealth = useCallback(async () => {
    setHealth({ kind: 'loading' });
    try {
      const result = await checkHealth();
      setHealth({ kind: 'ok', text: JSON.stringify(result) });
    } catch (err) {
      setHealth({
        kind: 'error',
        text: err instanceof Error ? err.message : 'Unable to reach /api/health',
      });
    }
  }, []);

  useEffect(() => {
    void loadHealth();
  }, [loadHealth]);

  async function handleSimulateTest() {
    setSimulate({ kind: 'loading' });
    try {
      const result = await simulateMatch('demo', auth.token);
      setSimulate({ kind: 'ok', text: `200 OK — ${JSON.stringify(result)}` });
    } catch (err) {
      if (err instanceof ApiError) {
        setSimulate({ kind: 'error', text: `${err.status} — ${err.message}` });
      } else {
        setSimulate({ kind: 'error', text: 'Request failed' });
      }
    }
  }

  return (
    <section className="w-full max-w-lg rounded-2xl border border-slate-800 bg-slate-900/90 p-5 shadow-2xl sm:p-8">
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div className="min-w-0">
          <h1 className="text-2xl font-bold tracking-tight text-white">Krikbuzz Live</h1>
          <p className="mt-1 truncate text-sm text-slate-300">
            Signed in as <span className="font-medium text-white">{auth.user.name}</span>
          </p>
          <p className="truncate text-xs text-slate-400">{auth.user.email}</p>
        </div>

        <span
          className={`inline-flex shrink-0 items-center rounded-full px-3 py-1 text-xs font-semibold ${
            auth.user.role === 'ADMIN'
              ? 'bg-amber-500/15 text-amber-300 ring-1 ring-amber-500/30'
              : 'bg-sky-500/15 text-sky-300 ring-1 ring-sky-500/30'
          }`}
        >
          {auth.user.role}
        </span>
      </div>

      <div className="mt-6 space-y-4">
        <div className="rounded-xl border border-slate-800 bg-slate-950/70 p-4">
          <div className="flex items-center justify-between gap-2">
            <span className="font-mono text-xs text-slate-400">GET /api/health</span>
            <button
              type="button"
              onClick={() => void loadHealth()}
              disabled={health.kind === 'loading'}
              className="text-xs font-medium text-emerald-400 hover:text-emerald-300 disabled:opacity-50"
            >
              Refresh
            </button>
          </div>
          {health.kind === 'loading' && (
            <p className="mt-2 text-sm text-slate-400">Checking backend…</p>
          )}
          {health.kind === 'ok' && (
            <pre className="mt-2 overflow-x-auto rounded-lg bg-slate-900 p-2.5 font-mono text-xs text-emerald-300">
              {health.text}
            </pre>
          )}
          {health.kind === 'error' && (
            <p className="mt-2 rounded-lg bg-rose-950/50 p-2.5 text-xs text-rose-300">
              {health.text}
            </p>
          )}
        </div>

        <div className="rounded-xl border border-slate-800 bg-slate-950/70 p-4">
          <div className="flex flex-wrap items-center justify-between gap-2">
            <span className="font-mono text-xs text-slate-400">POST /api/matches/demo/simulate</span>
            <button
              type="button"
              onClick={() => void handleSimulateTest()}
              disabled={simulate.kind === 'loading'}
              className="rounded-lg bg-slate-800 px-3 py-1.5 text-xs font-medium text-slate-100 transition hover:bg-slate-700 disabled:opacity-50"
            >
              {simulate.kind === 'loading' ? 'Testing…' : 'Test admin access'}
            </button>
          </div>
          {simulate.kind === 'ok' && (
            <p className="mt-2.5 rounded-lg bg-emerald-950/50 p-2.5 font-mono text-xs text-emerald-300">
              {simulate.text}
            </p>
          )}
          {simulate.kind === 'error' && (
            <p className="mt-2.5 rounded-lg bg-rose-950/50 p-2.5 font-mono text-xs text-rose-300">
              {simulate.text}
            </p>
          )}
        </div>
      </div>

      <button
        type="button"
        onClick={onLogout}
        className="mt-6 w-full rounded-xl border border-slate-700 bg-slate-800/70 px-4 py-2.5 text-sm font-semibold text-slate-100 transition hover:bg-slate-700 focus:outline-none focus:ring-2 focus:ring-slate-500"
      >
        Log out
      </button>
    </section>
  );
}
