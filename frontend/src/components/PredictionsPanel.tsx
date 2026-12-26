import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { createPrediction, fetchLeaderboard, fetchMyPredictions } from '../api/client';
import { ApiError, type AuthResponse } from '../types/auth';
import type { BallEvent, MatchSummary } from '../types/match';
import {
  PREDICTION_BUCKETS,
  type LeaderboardResponse,
  type PredictionBucket,
  type PredictionRecord,
} from '../types/prediction';

interface PredictionsPanelProps {
  match: MatchSummary;
  latestBall: BallEvent | null;
  auth: AuthResponse | null;
  onRequestSignIn: () => void;
}

interface TargetOver {
  innings: number;
  over: number;
}

type ActiveTab = 'predict' | 'leaderboard';

const SCORE_REFRESH_DELAY_MS = 450;
const FOLLOWUP_REFRESH_DELAY_MS = 1800;
const FALLBACK_POLL_MS = 10000;

function computeNextOpenOver(match: MatchSummary): {
  openTarget: TargetOver | null;
  lockedOverLabel: string | null;
  cycleLocked: boolean;
} {
  const sb = match.scoreboard;
  if (sb.status === 'COMPLETED') {
    return {
      openTarget: null,
      lockedOverLabel: `Cycle #${sb.cycle} finished — predictions reopen next cycle`,
      cycleLocked: true,
    };
  }

  if (sb.status === 'INNINGS_BREAK') {
    return {
      openTarget: { innings: 2, over: 0 },
      lockedOverLabel: 'Innings 1 finished (all overs locked)',
      cycleLocked: false,
    };
  }

  // Waiting or Live
  if (!sb.currentOverStarted) {
    return {
      openTarget: { innings: sb.innings, over: sb.currentOverNo },
      lockedOverLabel: null,
      cycleLocked: false,
    };
  }

  // Current over has started -> it is LOCKED; point fan to the next unstarted over.
  const lockedLabel = `Inn ${sb.innings} · Over ${sb.currentOverNo + 1} in progress (locked)`;
  if (sb.currentOverNo + 1 < sb.totalOvers) {
    return {
      openTarget: { innings: sb.innings, over: sb.currentOverNo + 1 },
      lockedOverLabel: lockedLabel,
      cycleLocked: false,
    };
  }
  if (sb.innings === 1) {
    return {
      openTarget: { innings: 2, over: 0 },
      lockedOverLabel: lockedLabel,
      cycleLocked: false,
    };
  }
  return {
    openTarget: null,
    lockedOverLabel: 'Final over in progress — predictions reopen next cycle',
    cycleLocked: true,
  };
}

function pointsBadge(points: number | null): { label: string; className: string } {
  if (points === null) {
    return {
      label: 'Pending',
      className: 'bg-slate-700/60 text-slate-200 ring-1 ring-slate-600/60',
    };
  }
  if (points === 10) {
    return {
      label: '+10 pts',
      className: 'bg-emerald-500/20 text-emerald-300 ring-1 ring-emerald-500/40',
    };
  }
  if (points === 3) {
    return {
      label: '+3 pts',
      className: 'bg-amber-500/20 text-amber-300 ring-1 ring-amber-500/40',
    };
  }
  return {
    label: '0 pts',
    className: 'bg-slate-800 text-slate-400 ring-1 ring-slate-700',
  };
}

export function PredictionsPanel({
  match,
  latestBall,
  auth,
  onRequestSignIn,
}: PredictionsPanelProps) {
  const [activeTab, setActiveTab] = useState<ActiveTab>('predict');
  const [selectedBucket, setSelectedBucket] = useState<PredictionBucket | null>(null);
  const [submitting, setSubmitting] = useState(false);
  const [submitFeedback, setSubmitFeedback] = useState<{
    kind: 'ok' | 'locked' | 'error';
    text: string;
  } | null>(null);

  const [predictions, setPredictions] = useState<PredictionRecord[]>([]);
  const [predsLoading, setPredsLoading] = useState(false);
  const [predsError, setPredsError] = useState<string | null>(null);

  const [leaderboard, setLeaderboard] = useState<LeaderboardResponse | null>(null);
  const [lbLoading, setLbLoading] = useState(true);
  const [lbError, setLbError] = useState<string | null>(null);
  const [lbCycleOnly, setLbCycleOnly] = useState(false);

  const refreshTimersRef = useRef<number[]>([]);
  const prevOverKeyRef = useRef<string | null>(null);
  const prevStatusRef = useRef<string | null>(null);
  const predictTabRef = useRef<HTMLButtonElement | null>(null);
  const leaderboardTabRef = useRef<HTMLButtonElement | null>(null);

  const clearScheduledRefreshes = useCallback(() => {
    for (const id of refreshTimersRef.current) {
      window.clearTimeout(id);
    }
    refreshTimersRef.current = [];
  }, []);

  const { openTarget, lockedOverLabel, cycleLocked } = useMemo(
    () => computeNextOpenOver(match),
    [match],
  );

  const targetKey = openTarget ? `${match.scoreboard.cycle}:${openTarget.innings}:${openTarget.over}` : null;

  const existingPredictionForTarget = useMemo(() => {
    if (!openTarget) return null;
    return (
      predictions.find(
        (p) =>
          p.cycle === match.scoreboard.cycle &&
          p.innings === openTarget.innings &&
          p.over === openTarget.over,
      ) ?? null
    );
  }, [predictions, match.scoreboard.cycle, openTarget]);

  const loadLeaderboard = useCallback(
    async (silent = false) => {
      if (!silent) {
        setLbLoading(true);
      }
      try {
        const cycle = lbCycleOnly ? match.scoreboard.cycle : undefined;
        const data = await fetchLeaderboard(match.id, cycle);
        setLeaderboard(data);
        setLbError(null);
      } catch (err) {
        const msg = err instanceof Error ? err.message : 'Unable to load leaderboard.';
        setLbError(msg);
      } finally {
        if (!silent) {
          setLbLoading(false);
        }
      }
    },
    [match.id, match.scoreboard.cycle, lbCycleOnly],
  );

  const loadMyPredictions = useCallback(
    async (silent = false) => {
      if (!auth) {
        setPredictions([]);
        setPredsError(null);
        setPredsLoading(false);
        return;
      }
      if (!silent) {
        setPredsLoading(true);
      }
      try {
        const data = await fetchMyPredictions(match.id, auth.token);
        setPredictions(data.predictions);
        setPredsError(null);
      } catch (err) {
        const msg = err instanceof Error ? err.message : 'Unable to load your predictions.';
        setPredsError(msg);
      } finally {
        if (!silent) {
          setPredsLoading(false);
        }
      }
    },
    [auth, match.id],
  );

  // Initial load and reload when match/auth/scope changes
  useEffect(() => {
    void loadLeaderboard(false);
  }, [loadLeaderboard]);

  useEffect(() => {
    void loadMyPredictions(false);
  }, [loadMyPredictions]);

  // Clear stale feedback when the open target over changes
  useEffect(() => {
    setSubmitFeedback(null);
    setSelectedBucket(null);
  }, [targetKey]);

  // Refresh leaderboard & user predictions shortly after an over ends or match status shifts
  useEffect(() => {
    const overKey = `${match.scoreboard.cycle}:${match.scoreboard.innings}:${match.scoreboard.currentOverNo}`;
    const status = match.scoreboard.status;
    const overChanged = prevOverKeyRef.current !== null && prevOverKeyRef.current !== overKey;
    const statusChanged = prevStatusRef.current !== null && prevStatusRef.current !== status;
    const ballEndedOver = latestBall !== null && latestBall.isLegal && latestBall.ballInOver === 6;

    prevOverKeyRef.current = overKey;
    prevStatusRef.current = status;

    if (overChanged || statusChanged || ballEndedOver) {
      clearScheduledRefreshes();
      const t1 = window.setTimeout(() => {
        void loadLeaderboard(true);
        void loadMyPredictions(true);
      }, SCORE_REFRESH_DELAY_MS);
      const t2 = window.setTimeout(() => {
        void loadLeaderboard(true);
        void loadMyPredictions(true);
      }, FOLLOWUP_REFRESH_DELAY_MS);
      refreshTimersRef.current = [t1, t2];
    }
  }, [
    match.scoreboard.cycle,
    match.scoreboard.innings,
    match.scoreboard.currentOverNo,
    match.scoreboard.status,
    latestBall,
    clearScheduledRefreshes,
    loadLeaderboard,
    loadMyPredictions,
  ]);

  // Gentle background refresh so leaderboard stays live even after async scoring or idle periods
  useEffect(() => {
    const timer = window.setInterval(() => {
      void loadLeaderboard(true);
      if (auth) {
        void loadMyPredictions(true);
      }
    }, FALLBACK_POLL_MS);
    return () => {
      window.clearInterval(timer);
      clearScheduledRefreshes();
    };
  }, [auth, loadLeaderboard, loadMyPredictions, clearScheduledRefreshes]);

  async function handleSubmit() {
    if (!auth) {
      onRequestSignIn();
      return;
    }
    if (!openTarget || !selectedBucket) return;

    setSubmitting(true);
    setSubmitFeedback(null);
    try {
      const saved = await createPrediction(match.id, auth.token, {
        innings: openTarget.innings,
        over: openTarget.over,
        bucket: selectedBucket,
      });
      setPredictions((prev) => {
        const filtered = prev.filter((p) => p.id !== saved.id);
        return [saved, ...filtered].sort(
          (a, b) => b.innings - a.innings || b.over - a.over,
        );
      });
      setSubmitFeedback({
        kind: 'ok',
        text: `Locked in ${saved.bucket} for Inn ${saved.innings}, Over ${saved.over + 1}.`,
      });
    } catch (err) {
      if (err instanceof ApiError && err.status === 409) {
        setSubmitFeedback({ kind: 'locked', text: err.message });
        void loadMyPredictions(true);
      } else if (err instanceof ApiError && err.status === 401) {
        onRequestSignIn();
      } else {
        setSubmitFeedback({
          kind: 'error',
          text: err instanceof Error ? err.message : 'Failed to submit prediction.',
        });
      }
    } finally {
      setSubmitting(false);
    }
  }

  const myRankEntry = useMemo(() => {
    if (!auth || !leaderboard) return null;
    return leaderboard.entries.find((e) => e.userId === auth.user.id) ?? null;
  }, [auth, leaderboard]);

  const isTargetLocked = cycleLocked || !openTarget || existingPredictionForTarget !== null;

  return (
    <section
      aria-label="Predictions and leaderboard"
      className="overflow-hidden rounded-2xl border border-slate-800 bg-slate-900/95 shadow-xl"
    >
      {/* Header & Tabs */}
      <div className="flex flex-wrap items-center justify-between gap-2 border-b border-slate-800/80 bg-slate-950/50 px-4 py-3 sm:px-6">
        <div
          role="tablist"
          aria-label="Predictions view"
          onKeyDown={(e) => {
            if (e.key === 'ArrowRight' || e.key === 'ArrowLeft') {
              e.preventDefault();
              const next: ActiveTab = activeTab === 'predict' ? 'leaderboard' : 'predict';
              setActiveTab(next);
              (next === 'predict' ? predictTabRef : leaderboardTabRef).current?.focus();
            } else if (e.key === 'Home') {
              e.preventDefault();
              setActiveTab('predict');
              predictTabRef.current?.focus();
            } else if (e.key === 'End') {
              e.preventDefault();
              setActiveTab('leaderboard');
              leaderboardTabRef.current?.focus();
            }
          }}
          className="flex items-center gap-1 rounded-xl bg-slate-900 p-1 ring-1 ring-slate-800"
        >
          <button
            ref={predictTabRef}
            type="button"
            role="tab"
            id="tab-predict"
            aria-selected={activeTab === 'predict'}
            aria-controls="panel-predict"
            tabIndex={activeTab === 'predict' ? 0 : -1}
            onClick={() => setActiveTab('predict')}
            className={`rounded-lg px-3 py-1.5 text-xs font-semibold transition ${
              activeTab === 'predict'
                ? 'bg-emerald-500 text-slate-950'
                : 'text-slate-300 hover:text-white'
            }`}
          >
            Predict Over
          </button>
          <button
            ref={leaderboardTabRef}
            type="button"
            role="tab"
            id="tab-leaderboard"
            aria-selected={activeTab === 'leaderboard'}
            aria-controls="panel-leaderboard"
            tabIndex={activeTab === 'leaderboard' ? 0 : -1}
            onClick={() => setActiveTab('leaderboard')}
            className={`inline-flex items-center gap-1.5 rounded-lg px-3 py-1.5 text-xs font-semibold transition ${
              activeTab === 'leaderboard'
                ? 'bg-emerald-500 text-slate-950'
                : 'text-slate-300 hover:text-white'
            }`}
          >
            Leaderboard
            {leaderboard && leaderboard.entries.length > 0 && (
              <span
                className={`rounded-full px-1.5 py-0.5 text-[10px] font-bold tabular-nums ${
                  activeTab === 'leaderboard'
                    ? 'bg-slate-950/20 text-slate-950'
                    : 'bg-slate-800 text-emerald-300'
                }`}
              >
                {leaderboard.entries.length}
              </span>
            )}
          </button>
        </div>

        <span className="text-[11px] font-medium text-slate-400">
          {myRankEntry
            ? `You: #${myRankEntry.rank} · ${myRankEntry.points} pts`
            : 'Exact 10 · Next 3'}
        </span>
      </div>

      {/* Predict Tab */}
      {activeTab === 'predict' && (
        <div
          id="panel-predict"
          role="tabpanel"
          aria-labelledby="tab-predict"
          className="space-y-4 p-4 sm:p-6"
        >
          {/* Open / Locked Status Banner */}
          <div className="flex flex-wrap items-center justify-between gap-2">
            <div className="min-w-0">
              {openTarget ? (
                <h2 className="text-sm font-bold text-white sm:text-base">
                  Inn {openTarget.innings} · Over {openTarget.over + 1}{' '}
                  <span className="font-normal text-slate-400">runs</span>
                </h2>
              ) : (
                <h2 className="text-sm font-bold text-white sm:text-base">Predictions paused</h2>
              )}
              {lockedOverLabel && (
                <p className="mt-0.5 text-xs text-amber-300/90">{lockedOverLabel}</p>
              )}
            </div>

            {isTargetLocked ? (
              <span className="inline-flex shrink-0 items-center gap-1.5 rounded-full bg-amber-500/15 px-2.5 py-1 text-[11px] font-bold text-amber-300 ring-1 ring-amber-500/30">
                Locked
              </span>
            ) : (
              <span className="inline-flex shrink-0 items-center gap-1.5 rounded-full bg-emerald-500/15 px-2.5 py-1 text-[11px] font-bold text-emerald-300 ring-1 ring-emerald-500/30">
                <span className="h-1.5 w-1.5 animate-pulse rounded-full bg-emerald-400" aria-hidden="true" />
                Open
              </span>
            )}
          </div>

          {/* Prediction Input / Locked / Loading / Error */}
          {predsLoading && predictions.length === 0 && auth ? (
            <div className="animate-pulse space-y-2.5" aria-busy="true" aria-label="Loading predictions">
              <div className="grid grid-cols-3 gap-2">
                <div className="h-16 rounded-xl bg-slate-800/80" />
                <div className="h-16 rounded-xl bg-slate-800/80" />
                <div className="h-16 rounded-xl bg-slate-800/80" />
              </div>
              <div className="h-10 rounded-xl bg-slate-800/60" />
            </div>
          ) : cycleLocked || !openTarget ? (
            <div className="rounded-xl border border-amber-500/30 bg-amber-500/10 px-4 py-4 text-center">
              <p className="text-sm font-semibold text-amber-200">All overs are locked</p>
              <p className="mt-1 text-xs text-amber-200/80">
                {lockedOverLabel ?? 'Waiting for the next cycle to begin.'}
              </p>
            </div>
          ) : existingPredictionForTarget ? (
            <div className="rounded-xl border border-emerald-500/30 bg-emerald-500/10 px-4 py-3.5">
              <div className="flex flex-wrap items-center justify-between gap-2">
                <div>
                  <p className="text-xs font-medium uppercase tracking-wider text-emerald-300/90">
                    Your locked pick
                  </p>
                  <p className="mt-0.5 text-lg font-extrabold text-white tabular-nums">
                    {existingPredictionForTarget.bucket} runs
                  </p>
                </div>
                <span
                  className={`rounded-full px-2.5 py-1 text-xs font-bold tabular-nums ${
                    pointsBadge(existingPredictionForTarget.points).className
                  }`}
                >
                  {pointsBadge(existingPredictionForTarget.points).label}
                </span>
              </div>
              <p className="mt-1.5 text-xs text-emerald-200/80">
                Waiting for Inn {existingPredictionForTarget.innings}, Over{' '}
                {existingPredictionForTarget.over + 1} to finish. You can only submit one pick per over.
              </p>
            </div>
          ) : (
            <div className="space-y-3">
              <div
                role="group"
                aria-label="Predicted run bucket"
                className="grid grid-cols-3 gap-2"
              >
                {PREDICTION_BUCKETS.map((option) => {
                  const active = selectedBucket === option.value;
                  return (
                    <button
                      key={option.value}
                      type="button"
                      aria-pressed={active}
                      disabled={submitting}
                      onClick={() => setSelectedBucket(option.value)}
                      className={`flex flex-col items-center justify-center rounded-xl border px-2 py-3 text-center transition ${
                        active
                          ? 'border-emerald-400 bg-emerald-500/20 text-white ring-1 ring-emerald-400/60'
                          : 'border-slate-700/80 bg-slate-950/70 text-slate-200 hover:border-slate-600 hover:bg-slate-800/70'
                      } disabled:opacity-60`}
                    >
                      <span className="text-base font-extrabold tabular-nums sm:text-lg">
                        {option.label}
                      </span>
                      <span className="mt-0.5 text-[11px] text-slate-400">{option.hint}</span>
                    </button>
                  );
                })}
              </div>

              {auth ? (
                <button
                  type="button"
                  disabled={!selectedBucket || submitting}
                  onClick={() => void handleSubmit()}
                  className="w-full rounded-xl bg-emerald-500 px-4 py-2.5 text-sm font-bold text-slate-950 transition hover:bg-emerald-400 disabled:cursor-not-allowed disabled:opacity-50"
                >
                  {submitting
                    ? 'Locking pick…'
                    : selectedBucket
                      ? `Lock ${selectedBucket} for Over ${openTarget.over + 1}`
                      : 'Select a run bucket'}
                </button>
              ) : (
                <button
                  type="button"
                  onClick={onRequestSignIn}
                  className="w-full rounded-xl border border-emerald-500/40 bg-emerald-500/15 px-4 py-2.5 text-sm font-semibold text-emerald-200 transition hover:bg-emerald-500/25"
                >
                  Sign in to predict Over {openTarget.over + 1}
                </button>
              )}
            </div>
          )}

          {/* Feedback messages */}
          {submitFeedback && (
            <div
              role={submitFeedback.kind === 'ok' ? 'status' : 'alert'}
              aria-live={submitFeedback.kind === 'ok' ? 'polite' : 'assertive'}
              className={`rounded-xl px-3.5 py-2.5 text-xs font-medium ${
                submitFeedback.kind === 'ok'
                  ? 'border border-emerald-500/30 bg-emerald-500/10 text-emerald-200'
                  : submitFeedback.kind === 'locked'
                    ? 'border border-amber-500/30 bg-amber-500/10 text-amber-200'
                    : 'border border-rose-500/30 bg-rose-950/40 text-rose-200'
              }`}
            >
              {submitFeedback.text}
            </div>
          )}

          {predsError && (
            <div
              role="alert"
              className="flex flex-wrap items-center justify-between gap-2 rounded-xl border border-rose-500/40 bg-rose-950/40 px-3.5 py-2.5 text-xs text-rose-200"
            >
              <span>{predsError}</span>
              <button
                type="button"
                onClick={() => void loadMyPredictions(false)}
                className="rounded-lg bg-rose-500/20 px-2.5 py-1 font-semibold text-rose-100 ring-1 ring-rose-400/40 hover:bg-rose-500/30"
              >
                Retry
              </button>
            </div>
          )}

          {/* My Picks (current cycle) */}
          {auth && (
            <div className="border-t border-slate-800/80 pt-3.5">
              <div className="flex items-center justify-between">
                <p className="text-[11px] font-semibold uppercase tracking-wider text-slate-400">
                  Your picks · Cycle #{match.scoreboard.cycle}
                </p>
                <span className="text-[11px] text-slate-500 tabular-nums">
                  {predictions.length} total
                </span>
              </div>

              {predictions.length === 0 ? (
                <p className="mt-2.5 rounded-xl border border-dashed border-slate-800 bg-slate-950/40 px-3 py-4 text-center text-xs text-slate-400">
                  No predictions yet this cycle. Pick a bucket before the over starts!
                </p>
              ) : (
                <ul className="mt-2.5 space-y-2">
                  {predictions.slice(0, 6).map((pred) => {
                    const badge = pointsBadge(pred.points);
                    return (
                      <li
                        key={pred.id}
                        className="flex flex-wrap items-center justify-between gap-2 rounded-xl border border-slate-800 bg-slate-950/60 px-3 py-2 text-xs"
                      >
                        <div className="min-w-0">
                          <span className="font-semibold text-white">
                            Inn {pred.innings} · Ov {pred.over + 1}
                          </span>
                          <span className="mx-1.5 text-slate-600">·</span>
                          <span className="font-medium text-emerald-300">{pred.bucket}</span>
                          {pred.actualRuns !== null && pred.actualBucket && (
                            <span className="block text-[11px] text-slate-400 sm:inline sm:ml-2">
                              Actual: {pred.actualRuns} runs ({pred.actualBucket})
                            </span>
                          )}
                        </div>
                        <span
                          className={`shrink-0 rounded-full px-2 py-0.5 text-[11px] font-bold tabular-nums ${badge.className}`}
                        >
                          {badge.label}
                        </span>
                      </li>
                    );
                  })}
                </ul>
              )}
            </div>
          )}

          <p className="text-[11px] text-slate-500">
            Scoring: 10 pts for the exact bucket, 3 pts for a neighbouring bucket (0–5 ↔ 6–10 ↔ 11+).
            Scored once after the over completes (or if an innings ends mid-over).
          </p>
        </div>
      )}

      {/* Leaderboard Tab */}
      {activeTab === 'leaderboard' && (
        <div
          id="panel-leaderboard"
          role="tabpanel"
          aria-labelledby="tab-leaderboard"
          className="space-y-3 p-4 sm:p-6"
        >
          <div className="flex flex-wrap items-center justify-between gap-2">
            <div>
              <h2 className="text-sm font-bold text-white sm:text-base">Leaderboard</h2>
              <p className="text-[11px] text-slate-400">
                Updates live after each scored over
                {leaderboard ? ` · ${leaderboard.totalScoredPredictions} scored` : ''}
              </p>
            </div>
            <div
              role="group"
              aria-label="Leaderboard scope"
              className="flex items-center gap-1 rounded-lg bg-slate-950 p-0.5 ring-1 ring-slate-800"
            >
              <button
                type="button"
                aria-pressed={!lbCycleOnly}
                onClick={() => setLbCycleOnly(false)}
                className={`rounded-md px-2 py-1 text-[11px] font-semibold transition ${
                  !lbCycleOnly ? 'bg-slate-800 text-white' : 'text-slate-400 hover:text-slate-200'
                }`}
              >
                Match
              </button>
              <button
                type="button"
                aria-pressed={lbCycleOnly}
                onClick={() => setLbCycleOnly(true)}
                className={`rounded-md px-2 py-1 text-[11px] font-semibold transition ${
                  lbCycleOnly ? 'bg-slate-800 text-white' : 'text-slate-400 hover:text-slate-200'
                }`}
              >
                Cycle #{match.scoreboard.cycle}
              </button>
            </div>
          </div>

          {lbLoading && !leaderboard ? (
            <div className="animate-pulse space-y-2" aria-busy="true" aria-label="Loading leaderboard">
              <div className="h-12 rounded-xl bg-slate-800/70" />
              <div className="h-12 rounded-xl bg-slate-800/70" />
              <div className="h-12 rounded-xl bg-slate-800/70" />
            </div>
          ) : lbError && !leaderboard ? (
            <div
              role="alert"
              className="rounded-xl border border-rose-500/40 bg-rose-950/30 p-5 text-center"
            >
              <p className="text-sm font-semibold text-rose-200">Unable to load leaderboard</p>
              <p className="mt-1 text-xs text-rose-300/90">{lbError}</p>
              <button
                type="button"
                onClick={() => void loadLeaderboard(false)}
                className="mt-3 rounded-lg bg-rose-500 px-4 py-1.5 text-xs font-semibold text-white hover:bg-rose-400"
              >
                Retry
              </button>
            </div>
          ) : !leaderboard || leaderboard.entries.length === 0 ? (
            <div className="rounded-xl border border-dashed border-slate-700 bg-slate-950/50 px-4 py-8 text-center">
              <p className="text-sm font-medium text-slate-200">No scores on the board yet</p>
              <p className="mt-1 text-xs text-slate-400">
                Predict an upcoming over and earn points once it finishes!
              </p>
            </div>
          ) : (
            <>
              {lbError && (
                <div
                  role="alert"
                  className="flex flex-wrap items-center justify-between gap-2 rounded-xl border border-rose-500/40 bg-rose-950/40 px-3 py-2 text-xs text-rose-200"
                >
                  <span>Refresh issue: {lbError}</span>
                  <button
                    type="button"
                    onClick={() => void loadLeaderboard(true)}
                    className="rounded bg-rose-500/20 px-2 py-0.5 font-semibold text-rose-100 ring-1 ring-rose-400/40"
                  >
                    Retry
                  </button>
                </div>
              )}

              <ul className="space-y-2">
                {leaderboard.entries.map((entry) => {
                  const isMe = auth?.user.id === entry.userId;
                  return (
                    <li
                      key={entry.userId}
                      className={`flex items-center justify-between gap-3 rounded-xl border px-3.5 py-2.5 ${
                        isMe
                          ? 'border-emerald-500/40 bg-emerald-500/10'
                          : 'border-slate-800 bg-slate-950/60'
                      }`}
                    >
                      <div className="flex min-w-0 items-center gap-3">
                        <span
                          className={`inline-flex h-7 w-7 shrink-0 items-center justify-center rounded-full text-xs font-extrabold tabular-nums ${
                            entry.rank === 1
                              ? 'bg-amber-400 text-slate-950'
                              : entry.rank === 2
                                ? 'bg-slate-300 text-slate-950'
                                : entry.rank === 3
                                  ? 'bg-amber-700 text-white'
                                  : 'bg-slate-800 text-slate-300'
                          }`}
                        >
                          {entry.rank}
                        </span>
                        <div className="min-w-0">
                          <p className="truncate text-sm font-semibold text-white">
                            {entry.name}
                            {isMe && (
                              <span className="ml-1.5 text-[11px] font-medium text-emerald-300">
                                (you)
                              </span>
                            )}
                          </p>
                          <p className="text-[11px] text-slate-400 tabular-nums">
                            {entry.predictionsScored} scored · {entry.exactHits} exact ·{' '}
                            {entry.neighbourHits} next
                          </p>
                        </div>
                      </div>
                      <span className="shrink-0 text-base font-extrabold text-emerald-300 tabular-nums">
                        {entry.points}
                        <span className="ml-1 text-[11px] font-semibold text-slate-400">pts</span>
                      </span>
                    </li>
                  );
                })}
              </ul>
            </>
          )}
        </div>
      )}
    </section>
  );
}
