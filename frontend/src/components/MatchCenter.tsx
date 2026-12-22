import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { fetchBallsSince, fetchMatches, simulateMatch } from '../api/client';
import { ApiError, type AuthResponse } from '../types/auth';
import type { BallEvent, MatchStatus, MatchSummary } from '../types/match';

const POLL_INTERVAL_MS = 2500;
const MAX_DISPLAY_BALLS = 200;

interface MatchCenterProps {
  auth: AuthResponse | null;
}

function formatRunRate(value: number): string {
  return value.toFixed(2);
}

function statusBadge(status: MatchStatus): { label: string; className: string; pulse: boolean } {
  switch (status) {
    case 'LIVE':
      return {
        label: 'LIVE',
        className: 'bg-emerald-500/15 text-emerald-300 ring-1 ring-emerald-500/30',
        pulse: true,
      };
    case 'INNINGS_BREAK':
      return {
        label: 'INNINGS BREAK',
        className: 'bg-amber-500/15 text-amber-300 ring-1 ring-amber-500/30',
        pulse: false,
      };
    case 'COMPLETED':
      return {
        label: 'COMPLETED',
        className: 'bg-sky-500/15 text-sky-300 ring-1 ring-sky-500/30',
        pulse: false,
      };
    default:
      return {
        label: 'WAITING',
        className: 'bg-slate-700/40 text-slate-300 ring-1 ring-slate-600/50',
        pulse: false,
      };
  }
}

function deliveryBadge(ball: BallEvent): { label: string; className: string } {
  if (ball.isWicket) {
    return {
      label: 'W',
      className: 'bg-rose-500 text-white ring-1 ring-rose-400/60',
    };
  }
  if (ball.extraType === 'WIDE') {
    const label = ball.extras > 1 ? `${ball.extras}wd` : 'wd';
    return {
      label,
      className: 'bg-sky-500/20 text-sky-200 ring-1 ring-sky-500/40',
    };
  }
  if (ball.extraType === 'NO_BALL') {
    const label = ball.runs > 0 ? `${ball.runs}+nb` : 'nb';
    return {
      label,
      className: 'bg-indigo-500/25 text-indigo-200 ring-1 ring-indigo-400/40',
    };
  }
  if (ball.extraType === 'BYE') {
    return {
      label: `${ball.extras}b`,
      className: 'bg-teal-500/20 text-teal-200 ring-1 ring-teal-500/40',
    };
  }
  if (ball.extraType === 'LEG_BYE') {
    return {
      label: `${ball.extras}lb`,
      className: 'bg-teal-500/20 text-teal-200 ring-1 ring-teal-500/40',
    };
  }
  if (ball.runs === 6) {
    return {
      label: '6',
      className: 'bg-amber-400 text-slate-950 ring-1 ring-amber-300',
    };
  }
  if (ball.runs === 4) {
    return {
      label: '4',
      className: 'bg-emerald-500 text-slate-950 ring-1 ring-emerald-400',
    };
  }
  if (ball.runs === 0) {
    return {
      label: '0',
      className: 'bg-slate-800 text-slate-300 ring-1 ring-slate-700',
    };
  }
  return {
    label: String(ball.runs),
    className: 'bg-slate-700/80 text-white ring-1 ring-slate-600',
  };
}

function extraLabel(ball: BallEvent): string | null {
  if (!ball.extraType) return null;
  const friendly = ball.extraType.replace('_', ' ');
  return `${friendly} +${ball.extras}`;
}

export function MatchCenter({ auth }: MatchCenterProps) {
  const [match, setMatch] = useState<MatchSummary | null>(null);
  const [balls, setBalls] = useState<BallEvent[]>([]);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [simulating, setSimulating] = useState(false);
  const [simMessage, setSimMessage] = useState<{ kind: 'ok' | 'error'; text: string } | null>(null);

  const lastSeqRef = useRef(0);
  const inFlightRef = useRef(false);
  const mountedRef = useRef(true);

  const poll = useCallback(async (isInitial = false) => {
    if (inFlightRef.current) return;
    inFlightRef.current = true;

    try {
      const matchesRes = await fetchMatches();
      if (!mountedRef.current) return;

      const selected = matchesRes.matches.find((m) => m.id === 'demo') ?? matchesRes.matches[0] ?? null;
      if (!selected) {
        setMatch(null);
        setBalls([]);
        lastSeqRef.current = 0;
        setError(null);
        setLoading(false);
        return;
      }

      // If the database was reset and server seq fell behind client seq, reload from 0.
      if (selected.lastSeq < lastSeqRef.current) {
        lastSeqRef.current = 0;
        setBalls([]);
      }

      const ballsRes = await fetchBallsSince(selected.id, lastSeqRef.current);
      if (!mountedRef.current) return;

      setMatch(selected);
      if (ballsRes.balls.length > 0) {
        const newestSeq = ballsRes.balls[ballsRes.balls.length - 1].seq;
        lastSeqRef.current = Math.max(lastSeqRef.current, newestSeq);

        setBalls((prev) => {
          const seen = new Set(prev.map((b) => b.seq));
          const merged = [...prev];
          for (const incoming of ballsRes.balls) {
            if (!seen.has(incoming.seq)) {
              merged.push(incoming);
            }
          }
          merged.sort((a, b) => b.seq - a.seq);
          return merged.slice(0, MAX_DISPLAY_BALLS);
        });
      }

      setError(null);
      if (isInitial) {
        setLoading(false);
      } else {
        setLoading(false);
      }
    } catch (err) {
      if (!mountedRef.current) return;
      const message =
        err instanceof Error ? err.message : 'Unable to load match data from the server.';
      setError(message);
      setLoading(false);
    } finally {
      inFlightRef.current = false;
    }
  }, []);

  useEffect(() => {
    mountedRef.current = true;
    void poll(true);
    const id = window.setInterval(() => {
      void poll(false);
    }, POLL_INTERVAL_MS);

    return () => {
      mountedRef.current = false;
      window.clearInterval(id);
    };
  }, [poll]);

  async function handleRetry() {
    setError(null);
    setLoading(true);
    await poll(true);
  }

  async function handleAdminSimulate() {
    if (!auth || !match) return;
    setSimulating(true);
    setSimMessage(null);
    try {
      const res = await simulateMatch(match.id, auth.token);
      setSimMessage({ kind: 'ok', text: res.message });
      await poll(false);
    } catch (err) {
      if (err instanceof ApiError) {
        setSimMessage({ kind: 'error', text: `${err.status}: ${err.message}` });
      } else {
        setSimMessage({ kind: 'error', text: 'Failed to simulate delivery' });
      }
    } finally {
      setSimulating(false);
    }
  }

  const currentOverBalls = useMemo(() => {
    if (!match || balls.length === 0) return [];
    const sb = match.scoreboard;
    const activeBalls = balls.filter(
      (b) => b.cycle === sb.cycle && b.innings === sb.innings,
    );
    if (activeBalls.length === 0) return [];
    const latestOver = activeBalls[0].over;
    return activeBalls
      .filter((b) => b.over === latestOver)
      .sort((a, b) => a.seq - b.seq);
  }, [match, balls]);

  if (loading && !match) {
    return (
      <div className="space-y-4" aria-busy="true" aria-label="Loading live scoreboard">
        <div className="animate-pulse rounded-2xl border border-slate-800 bg-slate-900/90 p-5 sm:p-6">
          <div className="flex items-center justify-between">
            <div className="h-4 w-32 rounded bg-slate-800" />
            <div className="h-5 w-16 rounded-full bg-slate-800" />
          </div>
          <div className="mt-5 h-10 w-44 rounded bg-slate-800" />
          <div className="mt-3 h-4 w-56 rounded bg-slate-800" />
          <div className="mt-6 grid grid-cols-2 gap-3">
            <div className="h-14 rounded-xl bg-slate-800/70" />
            <div className="h-14 rounded-xl bg-slate-800/70" />
          </div>
        </div>
        <div className="animate-pulse rounded-2xl border border-slate-800 bg-slate-900/90 p-5">
          <div className="h-4 w-36 rounded bg-slate-800" />
          <div className="mt-4 space-y-3">
            <div className="h-16 rounded-xl bg-slate-800/70" />
            <div className="h-16 rounded-xl bg-slate-800/70" />
            <div className="h-16 rounded-xl bg-slate-800/70" />
          </div>
        </div>
      </div>
    );
  }

  if (error && !match) {
    return (
      <section
        role="alert"
        className="rounded-2xl border border-rose-500/40 bg-rose-950/30 p-6 text-center shadow-xl"
      >
        <h2 className="text-lg font-semibold text-rose-200">Unable to load scoreboard</h2>
        <p className="mt-2 text-sm text-rose-300/90">{error}</p>
        <button
          type="button"
          onClick={() => void handleRetry()}
          className="mt-5 inline-flex items-center justify-center rounded-xl bg-rose-500 px-5 py-2.5 text-sm font-semibold text-white transition hover:bg-rose-400"
        >
          Retry
        </button>
      </section>
    );
  }

  if (!match) {
    return (
      <section className="rounded-2xl border border-slate-800 bg-slate-900/90 p-8 text-center">
        <h2 className="text-lg font-semibold text-white">No matches available</h2>
        <p className="mt-2 text-sm text-slate-400">
          Waiting for a live match to be configured on the server.
        </p>
      </section>
    );
  }

  const sb = match.scoreboard;
  const badge = statusBadge(sb.status);

  return (
    <div className="space-y-4">
      {error && (
        <div
          role="alert"
          className="flex flex-wrap items-center justify-between gap-2 rounded-xl border border-rose-500/40 bg-rose-950/40 px-4 py-3 text-sm text-rose-200"
        >
          <span>Connection issue: {error}</span>
          <button
            type="button"
            onClick={() => void poll(false)}
            className="rounded-lg bg-rose-500/20 px-3 py-1 text-xs font-semibold text-rose-100 ring-1 ring-rose-400/40 hover:bg-rose-500/30"
          >
            Retry
          </button>
        </div>
      )}

      {/* Scoreboard Card */}
      <section
        aria-label="Live scoreboard"
        className="overflow-hidden rounded-2xl border border-slate-800 bg-slate-900/95 shadow-2xl"
      >
        <div className="flex flex-wrap items-center justify-between gap-2 border-b border-slate-800/80 bg-slate-950/50 px-4 py-3 sm:px-6">
          <div className="min-w-0">
            <p className="truncate text-xs font-medium uppercase tracking-wider text-slate-400">
              {match.teamOne} vs {match.teamTwo}
            </p>
            <p className="mt-0.5 text-[11px] text-slate-500">
              Match <span className="font-mono text-slate-400">{match.id}</span> · Cycle{' '}
              <span className="font-semibold text-slate-300">#{sb.cycle}</span> · Innings{' '}
              <span className="font-semibold text-slate-300">{sb.innings}</span>
            </p>
          </div>
          <span
            className={`inline-flex shrink-0 items-center gap-1.5 rounded-full px-2.5 py-1 text-[11px] font-bold tracking-wide ${badge.className}`}
          >
            {badge.pulse && (
              <span className="h-2 w-2 animate-pulse rounded-full bg-emerald-400" aria-hidden="true" />
            )}
            {badge.label}
          </span>
        </div>

        <div className="p-4 sm:p-6">
          <div className="flex flex-wrap items-end justify-between gap-4">
            <div>
              <p className="text-sm font-medium text-emerald-300">{sb.battingTeam}</p>
              <div className="mt-1 flex items-baseline gap-2.5">
                <span className="text-4xl font-extrabold tracking-tight text-white tabular-nums sm:text-5xl">
                  {sb.runs}/{sb.wickets}
                </span>
                <span className="text-base font-medium text-slate-400 tabular-nums sm:text-lg">
                  ({sb.overs} / {sb.totalOvers} ov)
                </span>
              </div>
            </div>

            <div className="grid grid-cols-2 gap-2 text-right sm:gap-3">
              <div className="rounded-xl border border-slate-800 bg-slate-950/70 px-3 py-2">
                <p className="text-[10px] font-medium uppercase tracking-wider text-slate-400">
                  Run Rate
                </p>
                <p className="mt-0.5 text-lg font-bold text-white tabular-nums">
                  {formatRunRate(sb.runRate)}
                </p>
              </div>
              <div className="rounded-xl border border-slate-800 bg-slate-950/70 px-3 py-2">
                <p className="text-[10px] font-medium uppercase tracking-wider text-slate-400">
                  {sb.target !== null ? 'Target' : 'Seq'}
                </p>
                <p className="mt-0.5 text-lg font-bold text-white tabular-nums">
                  {sb.target !== null ? sb.target : `#${sb.lastSeq}`}
                </p>
              </div>
            </div>
          </div>

          {sb.firstInnings && (
            <p className="mt-3 text-xs text-slate-400">
              1st innings: <span className="font-semibold text-slate-200">{sb.firstInnings.battingTeam}</span>{' '}
              {sb.firstInnings.runs}/{sb.firstInnings.wickets} ({sb.firstInnings.overs} ov)
            </p>
          )}

          {sb.innings === 2 && sb.target !== null && sb.status === 'LIVE' && (
            <div className="mt-3 rounded-xl border border-amber-500/30 bg-amber-500/10 px-3.5 py-2.5 text-xs font-medium text-amber-200 sm:text-sm">
              Need <span className="font-bold text-white tabular-nums">{sb.runsRequired}</span>{' '}
              {sb.runsRequired === 1 ? 'run' : 'runs'} off{' '}
              <span className="font-bold text-white tabular-nums">{sb.ballsRemaining}</span>{' '}
              {sb.ballsRemaining === 1 ? 'ball' : 'balls'}
              {sb.requiredRunRate !== null && (
                <>
                  {' '}· RRR <span className="font-bold text-white tabular-nums">{formatRunRate(sb.requiredRunRate)}</span>
                </>
              )}
            </div>
          )}

          {sb.status === 'INNINGS_BREAK' && sb.target !== null && (
            <div className="mt-3 rounded-xl border border-amber-500/30 bg-amber-500/10 px-3.5 py-2.5 text-xs font-medium text-amber-200 sm:text-sm">
              Innings break — {match.teamTwo} need <span className="font-bold text-white">{sb.target}</span> to win.
            </div>
          )}

          {sb.result && (
            <div className="mt-3 rounded-xl border border-sky-500/30 bg-sky-500/10 px-3.5 py-2.5 text-sm font-semibold text-sky-200">
              {sb.result} · Next cycle starting shortly…
            </div>
          )}

          {/* At the Crease */}
          <div className="mt-4 grid grid-cols-1 gap-2.5 sm:grid-cols-2">
            <div className="rounded-xl border border-slate-800 bg-slate-950/60 px-3.5 py-2.5">
              <p className="text-[10px] font-medium uppercase tracking-wider text-slate-400">
                Batters
              </p>
              <div className="mt-1 space-y-0.5 text-sm">
                <p className="flex items-center justify-between gap-2 font-semibold text-white">
                  <span className="truncate">{sb.striker}</span>
                  <span className="shrink-0 text-xs font-bold text-emerald-400">*</span>
                </p>
                <p className="truncate text-slate-400">{sb.nonStriker}</p>
              </div>
            </div>
            <div className="rounded-xl border border-slate-800 bg-slate-950/60 px-3.5 py-2.5">
              <p className="text-[10px] font-medium uppercase tracking-wider text-slate-400">
                Bowler
              </p>
              <p className="mt-1 truncate text-sm font-semibold text-white">{sb.bowler}</p>
              <p className="mt-0.5 truncate text-xs text-slate-400">
                {sb.bowlingTeam} · seq #{sb.lastSeq}
              </p>
            </div>
          </div>

          {/* This Over */}
          {currentOverBalls.length > 0 && (
            <div className="mt-4 flex flex-wrap items-center gap-2 border-t border-slate-800/80 pt-3.5">
              <span className="text-xs font-medium text-slate-400">
                Over {currentOverBalls[0].over + 1}:
              </span>
              <div className="flex flex-wrap gap-1.5">
                {currentOverBalls.map((ball) => {
                  const style = deliveryBadge(ball);
                  return (
                    <span
                      key={ball.seq}
                      title={`${ball.overDisplay} — ${ball.commentary}`}
                      className={`inline-flex h-7 min-w-7 items-center justify-center rounded-full px-2 text-xs font-bold tabular-nums ${style.className}`}
                    >
                      {style.label}
                    </span>
                  );
                })}
              </div>
            </div>
          )}

          {/* Admin Simulate Control */}
          {auth?.user.role === 'ADMIN' && (
            <div className="mt-4 flex flex-wrap items-center justify-between gap-2 border-t border-slate-800/80 pt-3.5">
              <span className="text-xs text-amber-300">Admin control</span>
              <div className="flex items-center gap-2">
                <button
                  type="button"
                  onClick={() => void handleAdminSimulate()}
                  disabled={simulating}
                  className="rounded-lg bg-amber-500 px-3 py-1.5 text-xs font-semibold text-slate-950 transition hover:bg-amber-400 disabled:opacity-60"
                >
                  {simulating ? 'Simulating…' : 'Simulate next ball'}
                </button>
              </div>
              {simMessage && (
                <p
                  className={`w-full text-xs ${
                    simMessage.kind === 'ok' ? 'text-emerald-300' : 'text-rose-300'
                  }`}
                >
                  {simMessage.text}
                </p>
              )}
            </div>
          )}
        </div>
      </section>

      {/* Ball-by-Ball Feed */}
      <section
        aria-label="Ball-by-ball feed"
        className="rounded-2xl border border-slate-800 bg-slate-900/95 p-4 shadow-xl sm:p-6"
      >
        <div className="flex items-center justify-between gap-2">
          <h2 className="text-base font-bold text-white sm:text-lg">Ball-by-ball</h2>
          <span className="text-xs text-slate-400 tabular-nums">
            {balls.length > 0 ? `Showing ${balls.length} · Polling 2.5s` : 'Polling 2.5s'}
          </span>
        </div>

        {balls.length === 0 ? (
          <div className="mt-4 rounded-xl border border-dashed border-slate-700 bg-slate-950/50 px-4 py-10 text-center">
            <p className="text-sm font-medium text-slate-200">Waiting for the first delivery…</p>
            <p className="mt-1 text-xs text-slate-400">
              A new ball is bowled every 2.5 seconds. Stay tuned!
            </p>
          </div>
        ) : (
          <ul className="mt-4 divide-y divide-slate-800/80">
            {balls.map((ball) => {
              const badgeStyle = deliveryBadge(ball);
              const extra = extraLabel(ball);
              return (
                <li key={ball.seq} className="flex items-start gap-3 py-3 first:pt-1 last:pb-1">
                  <div className="flex w-11 shrink-0 flex-col items-center gap-1">
                    <span
                      className={`inline-flex h-8 min-w-8 items-center justify-center rounded-full px-2 text-xs font-extrabold tabular-nums ${badgeStyle.className}`}
                    >
                      {badgeStyle.label}
                    </span>
                    <span className="font-mono text-[11px] font-medium text-slate-400 tabular-nums">
                      {ball.overDisplay}
                    </span>
                  </div>

                  <div className="min-w-0 flex-1">
                    <div className="flex flex-wrap items-center gap-x-2 gap-y-0.5 text-xs">
                      <span className="font-semibold text-white">{ball.bowler}</span>
                      <span className="text-slate-500">to</span>
                      <span className="font-semibold text-emerald-300">{ball.batter}</span>
                      {extra && (
                        <span className="rounded bg-sky-500/15 px-1.5 py-0.5 text-[10px] font-semibold text-sky-300">
                          {extra}
                        </span>
                      )}
                      {!ball.isLegal && (
                        <span className="rounded bg-slate-800 px-1.5 py-0.5 text-[10px] font-medium text-slate-300">
                          no legal ball
                        </span>
                      )}
                    </div>

                    <p className="mt-1 text-sm leading-snug text-slate-200">{ball.commentary}</p>

                    <div className="mt-1.5 flex flex-wrap items-center gap-x-3 gap-y-1 text-[11px] text-slate-500">
                      <span>C{ball.cycle} · Inn {ball.innings}</span>
                      <span>seq #{ball.seq}</span>
                      <span>Non-striker: {ball.nonStriker}</span>
                      {ball.dismissedPlayer && (
                        <span className="font-semibold text-rose-300">
                          OUT: {ball.dismissedPlayer} ({ball.wicketType ?? 'WICKET'})
                        </span>
                      )}
                    </div>
                  </div>
                </li>
              );
            })}
          </ul>
        )}
      </section>
    </div>
  );
}
