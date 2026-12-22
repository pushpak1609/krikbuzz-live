import { useCallback, useEffect, useState } from 'react';

interface HealthResponse {
  status: string;
}

type CheckState =
  | { kind: 'loading' }
  | { kind: 'ok'; payload: HealthResponse; raw: string; checkedAt: string }
  | { kind: 'error'; message: string; checkedAt: string };

export default function App() {
  const [state, setState] = useState<CheckState>({ kind: 'loading' });

  const checkHealth = useCallback(async () => {
    setState({ kind: 'loading' });
    try {
      const response = await fetch('/api/health');
      const raw = await response.text();
      const checkedAt = new Date().toLocaleTimeString();

      if (!response.ok) {
        setState({
          kind: 'error',
          message: `HTTP ${response.status}: ${raw || response.statusText}`,
          checkedAt,
        });
        return;
      }

      const payload = JSON.parse(raw) as HealthResponse;
      setState({ kind: 'ok', payload, raw, checkedAt });
    } catch (err) {
      setState({
        kind: 'error',
        message: err instanceof Error ? err.message : 'Unable to reach /api/health',
        checkedAt: new Date().toLocaleTimeString(),
      });
    }
  }, []);

  useEffect(() => {
    void checkHealth();
  }, [checkHealth]);

  return (
    <main className="min-h-screen flex items-center justify-center bg-slate-950 px-4">
      <div className="w-full max-w-md rounded-2xl border border-slate-800 bg-slate-900/80 p-8 shadow-xl">
        <div className="flex items-center justify-between">
          <div>
            <h1 className="text-2xl font-bold tracking-tight text-white">
              Krikbuzz Live
            </h1>
            <p className="mt-1 text-sm text-slate-400">
              Real-time cricket match centre
            </p>
          </div>
          <span
            className={`inline-flex items-center gap-1.5 rounded-full px-3 py-1 text-xs font-medium ${
              state.kind === 'ok'
                ? 'bg-emerald-500/15 text-emerald-400 ring-1 ring-emerald-500/30'
                : state.kind === 'error'
                  ? 'bg-rose-500/15 text-rose-400 ring-1 ring-rose-500/30'
                  : 'bg-slate-700/50 text-slate-300 ring-1 ring-slate-600'
            }`}
          >
            <span
              className={`h-2 w-2 rounded-full ${
                state.kind === 'ok'
                  ? 'bg-emerald-400'
                  : state.kind === 'error'
                    ? 'bg-rose-400'
                    : 'bg-slate-400 animate-pulse'
              }`}
            />
            {state.kind === 'ok'
              ? state.payload.status
              : state.kind === 'error'
                ? 'error'
                : 'checking'}
          </span>
        </div>

        <section className="mt-6 rounded-xl border border-slate-800 bg-slate-950/70 p-4">
          <div className="flex items-center justify-between text-xs text-slate-400">
            <span className="font-mono">GET /api/health</span>
            {state.kind !== 'loading' && <span>Checked at {state.checkedAt}</span>}
          </div>

          {state.kind === 'loading' && (
            <p className="mt-3 text-sm text-slate-400">Contacting backend…</p>
          )}

          {state.kind === 'ok' && (
            <pre className="mt-3 overflow-x-auto rounded-lg bg-slate-900 p-3 font-mono text-sm text-emerald-300">
              {state.raw}
            </pre>
          )}

          {state.kind === 'error' && (
            <p className="mt-3 rounded-lg bg-rose-950/50 p-3 text-sm text-rose-300">
              {state.message}
            </p>
          )}
        </section>

        <button
          type="button"
          onClick={() => void checkHealth()}
          disabled={state.kind === 'loading'}
          className="mt-6 w-full rounded-xl bg-emerald-500 px-4 py-2.5 text-sm font-semibold text-slate-950 transition hover:bg-emerald-400 disabled:cursor-not-allowed disabled:opacity-50"
        >
          {state.kind === 'loading' ? 'Checking…' : 'Check Again'}
        </button>
      </div>
    </main>
  );
}
