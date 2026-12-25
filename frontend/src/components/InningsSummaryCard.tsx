import { useCallback, useEffect, useState } from 'react';
import { fetchInningsSummaries } from '../api/client';
import type { InningsSummaryRecord } from '../types/ai';

interface InningsSummaryCardProps {
  matchId: string;
  currentCycle: number;
  liveSummary: InningsSummaryRecord | null;
}

function mergeSummaries(
  existing: InningsSummaryRecord[],
  incoming: InningsSummaryRecord[],
): InningsSummaryRecord[] {
  const byKey = new Map<string, InningsSummaryRecord>();
  for (const s of existing) {
    byKey.set(`${s.cycle}:${s.innings}`, s);
  }
  for (const s of incoming) {
    byKey.set(`${s.cycle}:${s.innings}`, s);
  }
  return Array.from(byKey.values())
    .sort((a, b) => (b.cycle !== a.cycle ? b.cycle - a.cycle : b.innings - a.innings))
    .slice(0, 2);
}

export function InningsSummaryCard({
  matchId,
  currentCycle,
  liveSummary,
}: InningsSummaryCardProps) {
  const [summaries, setSummaries] = useState<InningsSummaryRecord[]>([]);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);

  const loadSummaries = useCallback(async () => {
    setLoading(true);
    try {
      const res = await fetchInningsSummaries(matchId);
      setSummaries((prev) => mergeSummaries(prev, res.summaries));
      setError(null);
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Unable to load innings summaries.');
    } finally {
      setLoading(false);
    }
  }, [matchId]);

  useEffect(() => {
    setSummaries([]);
  }, [matchId]);

  useEffect(() => {
    void loadSummaries();
  }, [loadSummaries, currentCycle]);

  useEffect(() => {
    if (!liveSummary || liveSummary.matchId !== matchId) return;
    setSummaries((prev) => mergeSummaries(prev, [liveSummary]));
    setError(null);
    setLoading(false);
  }, [liveSummary, matchId]);

  return (
    <section
      aria-label="Innings summaries"
      className="rounded-2xl border border-slate-800 bg-slate-900/95 p-4 shadow-xl sm:p-6"
    >
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div className="flex items-center gap-2">
          <h2 className="text-base font-bold text-white sm:text-lg">Innings recap</h2>
          <span className="rounded-full bg-violet-500/15 px-2 py-0.5 text-[10px] font-semibold text-violet-300 ring-1 ring-violet-500/30">
            3 highlights
          </span>
        </div>
        <button
          type="button"
          onClick={() => void loadSummaries()}
          disabled={loading}
          aria-label="Refresh innings summaries"
          className="rounded-lg bg-slate-800 px-2.5 py-1 text-[11px] font-semibold text-slate-200 transition hover:bg-slate-700 disabled:opacity-50"
        >
          Refresh
        </button>
      </div>

      {loading && summaries.length === 0 ? (
        <div className="mt-4 animate-pulse space-y-2.5" aria-busy="true">
          <div className="h-4 w-48 rounded bg-slate-800" />
          <div className="h-10 rounded-xl bg-slate-800/70" />
          <div className="h-7 rounded-lg bg-slate-800/60" />
          <div className="h-7 rounded-lg bg-slate-800/60" />
          <div className="h-7 rounded-lg bg-slate-800/60" />
        </div>
      ) : error && summaries.length === 0 ? (
        <div
          role="alert"
          className="mt-4 rounded-xl border border-rose-500/30 bg-rose-950/30 p-4 text-center"
        >
          <p className="text-xs text-rose-200 sm:text-sm">{error}</p>
          <button
            type="button"
            onClick={() => void loadSummaries()}
            className="mt-3 rounded-lg bg-rose-500/20 px-3 py-1.5 text-xs font-semibold text-rose-100 ring-1 ring-rose-400/40 hover:bg-rose-500/30"
          >
            Retry
          </button>
        </div>
      ) : summaries.length === 0 ? (
        <div className="mt-4 rounded-xl border border-dashed border-slate-700 bg-slate-950/50 px-4 py-6 text-center">
          <p className="text-sm font-medium text-slate-200">No innings finished yet</p>
          <p className="mt-1 text-xs text-slate-400">
            A grounded summary with 3 key highlights will appear automatically when an innings ends.
          </p>
        </div>
      ) : (
        <div className="mt-4 space-y-3">
          {error && (
            <p role="alert" className="text-xs text-rose-300">
              {error}
            </p>
          )}
          {summaries.map((item) => (
            <article
              key={`${item.cycle}-${item.innings}`}
              className="rounded-xl border border-slate-800 bg-slate-950/70 p-3.5 sm:p-4"
            >
              <div className="flex flex-wrap items-center justify-between gap-2">
                <div className="min-w-0">
                  <p className="text-xs font-semibold uppercase tracking-wide text-slate-400">
                    Cycle #{item.cycle} · Innings {item.innings}
                  </p>
                  <p className="mt-0.5 text-sm font-bold text-white">
                    {item.battingTeam}{' '}
                    <span className="tabular-nums text-emerald-300">
                      {item.runs}/{item.wickets}
                    </span>{' '}
                    <span className="text-xs font-normal text-slate-400 tabular-nums">
                      ({item.overs} ov)
                    </span>
                  </p>
                </div>
                <span
                  className={`shrink-0 rounded-full px-2 py-0.5 text-[10px] font-semibold ${
                    item.source === 'GEMINI'
                      ? 'bg-violet-500/15 text-violet-300 ring-1 ring-violet-500/30'
                      : 'bg-slate-800 text-slate-300 ring-1 ring-slate-700'
                  }`}
                >
                  {item.source === 'GEMINI' ? 'AI grounded' : 'Match stats'}
                </span>
              </div>

              <p className="mt-2.5 break-words text-sm leading-snug text-slate-200">{item.summary}</p>

              <ol className="mt-3 space-y-1.5">
                {item.highlights.slice(0, 3).map((highlight, idx) => (
                  <li
                    key={`${item.id}-h-${idx}`}
                    className="flex items-start gap-2 rounded-lg bg-slate-900/90 px-2.5 py-2 text-xs leading-snug text-slate-200"
                  >
                    <span className="inline-flex h-4 w-4 shrink-0 items-center justify-center rounded-full bg-emerald-500/20 text-[10px] font-bold text-emerald-300">
                      {idx + 1}
                    </span>
                    <span className="min-w-0 break-words">{highlight}</span>
                  </li>
                ))}
              </ol>
            </article>
          ))}
        </div>
      )}
    </section>
  );
}
