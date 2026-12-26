import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { fetchMatchesWithMeta, simulateMatch } from '../api/client';
import { groupBallsByOver } from '../utils/ballGroups';
import {
  formatLastUpdated,
  loadOfflineSnapshot,
  saveOfflineSnapshot,
} from '../utils/offlineSnapshot';
import { AskMatchPanel } from './AskMatchPanel';
import { FanChatPanel } from './FanChatPanel';
import { InningsSummaryCard } from './InningsSummaryCard';
import { PredictionsPanel } from './PredictionsPanel';
import { WicketAlertsButton } from './WicketAlertsButton';
import { ApiError, type AuthResponse } from '../types/auth';
import type {
  InningsSummaryRecord,
  WsCommentaryMessage,
  WsInningsSummaryMessage,
} from '../types/ai';
import type {
  BallEvent,
  ConnectionStatus,
  MatchStatus,
  MatchSummary,
  WsBallMessage,
} from '../types/match';

const MAX_DISPLAY_BALLS = 200;
const INITIAL_VISIBLE_BALLS = 12;
const BASE_BACKOFF_MS = 1000;
const MAX_BACKOFF_MS = 15000;
const SCOREBOARD_REFRESH_DEBOUNCE_MS = 150;

type MobileTab = 'live' | 'predict' | 'chat';

const MOBILE_TABS: { id: MobileTab; label: string }[] = [
  { id: 'live', label: 'Live' },
  { id: 'predict', label: 'Predict' },
  { id: 'chat', label: 'Chat' },
];

interface MatchCenterProps {
  auth: AuthResponse | null;
  onRequestSignIn: () => void;
}

function buildWebSocketUrl(matchId: string, since: number): string {
  const protocol = window.location.protocol === 'https:' ? 'wss:' : 'ws:';
  return `${protocol}//${window.location.host}/ws?matchId=${encodeURIComponent(matchId)}&since=${encodeURIComponent(String(since))}`;
}

function connectionBadge(
  status: ConnectionStatus,
  retryDelaySec: number | null,
): { label: string; dotClass: string; badgeClass: string } {
  switch (status) {
    case 'connected':
      return {
        label: 'Live',
        dotClass: 'bg-emerald-400',
        badgeClass: 'bg-emerald-500/15 text-emerald-300 ring-1 ring-emerald-500/30',
      };
    case 'reconnecting':
      return {
        label: retryDelaySec ? `Reconnecting in ${retryDelaySec}s…` : 'Reconnecting…',
        dotClass: 'bg-amber-400 animate-pulse',
        badgeClass: 'bg-amber-500/15 text-amber-300 ring-1 ring-amber-500/30',
      };
    case 'connecting':
      return {
        label: 'Connecting…',
        dotClass: 'bg-sky-400 animate-pulse',
        badgeClass: 'bg-sky-500/15 text-sky-300 ring-1 ring-sky-500/30',
      };
    default:
      return {
        label: 'Disconnected',
        dotClass: 'bg-rose-400',
        badgeClass: 'bg-rose-500/15 text-rose-300 ring-1 ring-rose-500/30',
      };
  }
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

export function MatchCenter({ auth, onRequestSignIn }: MatchCenterProps) {
  const [match, setMatch] = useState<MatchSummary | null>(null);
  const [balls, setBalls] = useState<BallEvent[]>([]);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [connectionStatus, setConnectionStatus] = useState<ConnectionStatus>('connecting');
  const [retryDelaySec, setRetryDelaySec] = useState<number | null>(null);
  const [lastSeq, setLastSeq] = useState(0);
  const [simulating, setSimulating] = useState(false);
  const [simMessage, setSimMessage] = useState<{ kind: 'ok' | 'error'; text: string } | null>(null);
  const [liveSummary, setLiveSummary] = useState<InningsSummaryRecord | null>(null);
  const [isOfflineView, setIsOfflineView] = useState(
    () => typeof navigator !== 'undefined' && navigator.onLine === false,
  );
  const [lastUpdatedAt, setLastUpdatedAt] = useState<string | null>(null);
  const [activeMobileTab, setActiveMobileTab] = useState<MobileTab>('live');
  const [showAllBalls, setShowAllBalls] = useState(false);
  const [isDesktop, setIsDesktop] = useState(() =>
    typeof window !== 'undefined' && typeof window.matchMedia === 'function'
      ? window.matchMedia('(min-width: 768px)').matches
      : false,
  );

  const mobileTabRefs = useRef<Partial<Record<MobileTab, HTMLButtonElement | null>>>({});

  const matchIdRef = useRef<string | null>(null);
  const matchRef = useRef<MatchSummary | null>(null);
  const ballsRef = useRef<BallEvent[]>([]);
  const lastUpdatedAtRef = useRef<string | null>(null);
  const lastSeqRef = useRef(0);
  const wsRef = useRef<WebSocket | null>(null);
  const reconnectTimerRef = useRef<number | null>(null);
  const scoreboardTimerRef = useRef<number | null>(null);
  const retryAttemptRef = useRef(0);
  const disposedRef = useRef(false);

  const persistSnapshot = useCallback((nextMatch: MatchSummary, nextBalls: BallEvent[]) => {
    const now = new Date().toISOString();
    lastUpdatedAtRef.current = now;
    setLastUpdatedAt(now);
    saveOfflineSnapshot(nextMatch, nextBalls, now);
  }, []);

  const applyOfflineSnapshot = useCallback((): boolean => {
    const snapshot = loadOfflineSnapshot();
    if (!snapshot) return false;
    matchIdRef.current = snapshot.match.id;
    matchRef.current = snapshot.match;
    setMatch(snapshot.match);
    if (ballsRef.current.length === 0 && snapshot.balls.length > 0) {
      ballsRef.current = snapshot.balls;
      setBalls(snapshot.balls);
      const maxSeq = snapshot.balls.reduce((acc, b) => Math.max(acc, b.seq), 0);
      lastSeqRef.current = maxSeq;
      setLastSeq(maxSeq);
    }
    lastUpdatedAtRef.current = snapshot.updatedAt;
    setLastUpdatedAt(snapshot.updatedAt);
    setIsOfflineView(true);
    setError(null);
    setLoading(false);
    setConnectionStatus('disconnected');
    return true;
  }, []);

  const clearReconnectTimer = useCallback(() => {
    if (reconnectTimerRef.current !== null) {
      window.clearTimeout(reconnectTimerRef.current);
      reconnectTimerRef.current = null;
    }
  }, []);

  const clearScoreboardTimer = useCallback(() => {
    if (scoreboardTimerRef.current !== null) {
      window.clearTimeout(scoreboardTimerRef.current);
      scoreboardTimerRef.current = null;
    }
  }, []);

  const refreshMatchSummary = useCallback(async (preferredId?: string | null) => {
    try {
      const { data: matchesRes, fromOfflineCache } = await fetchMatchesWithMeta();
      if (disposedRef.current) return null;

      const selected =
        (preferredId ? matchesRes.matches.find((m) => m.id === preferredId) : null) ??
        matchesRes.matches.find((m) => m.id === 'demo') ??
        matchesRes.matches[0] ??
        null;

      if (!selected) {
        matchIdRef.current = null;
        matchRef.current = null;
        ballsRef.current = [];
        setMatch(null);
        setBalls([]);
        lastSeqRef.current = 0;
        setLastSeq(0);
        setIsOfflineView(false);
        setError(null);
        setLoading(false);
        return null;
      }

      if (fromOfflineCache) {
        const snapshot = loadOfflineSnapshot();
        matchIdRef.current = selected.id;
        matchRef.current = selected;
        setMatch(selected);
        if (ballsRef.current.length === 0 && snapshot?.balls.length) {
          ballsRef.current = snapshot.balls;
          setBalls(snapshot.balls);
          const maxSeq = snapshot.balls.reduce((acc, b) => Math.max(acc, b.seq), 0);
          lastSeqRef.current = maxSeq;
          setLastSeq(maxSeq);
        }
        if (snapshot?.updatedAt) {
          lastUpdatedAtRef.current = snapshot.updatedAt;
          setLastUpdatedAt(snapshot.updatedAt);
        }
        setIsOfflineView(true);
        setError(null);
        setLoading(false);
        setConnectionStatus('disconnected');
        return null;
      }

      // If the database was reset and server seq fell behind client seq, reset to 0.
      if (selected.lastSeq < lastSeqRef.current) {
        lastSeqRef.current = 0;
        setLastSeq(0);
        ballsRef.current = [];
        setBalls([]);
      }

      matchIdRef.current = selected.id;
      matchRef.current = selected;
      setMatch(selected);
      setIsOfflineView(false);
      setError(null);
      setLoading(false);
      persistSnapshot(selected, ballsRef.current);
      return selected;
    } catch (err) {
      if (disposedRef.current) return null;
      if (typeof navigator !== 'undefined' && navigator.onLine === false) {
        if (matchRef.current) {
          setIsOfflineView(true);
          setError(null);
          setLoading(false);
          setConnectionStatus('disconnected');
          return null;
        }
        if (applyOfflineSnapshot()) {
          return null;
        }
      }
      if (!matchRef.current && applyOfflineSnapshot()) {
        return null;
      }
      if (matchRef.current && lastUpdatedAtRef.current) {
        setIsOfflineView(true);
      }
      const message =
        err instanceof Error ? err.message : 'Unable to load match data from the server.';
      setError(message);
      setLoading(false);
      return null;
    }
  }, [applyOfflineSnapshot, persistSnapshot]);

  const scheduleScoreboardRefresh = useCallback(() => {
    if (scoreboardTimerRef.current !== null) return;
    scoreboardTimerRef.current = window.setTimeout(() => {
      scoreboardTimerRef.current = null;
      void refreshMatchSummary(matchIdRef.current);
    }, SCOREBOARD_REFRESH_DEBOUNCE_MS);
  }, [refreshMatchSummary]);

  const connectWebSocketRef = useRef<(matchId: string) => void>(() => {});

  const scheduleReconnect = useCallback(
    (matchId: string) => {
      if (disposedRef.current) return;
      clearReconnectTimer();

      const attempt = retryAttemptRef.current;
      retryAttemptRef.current = attempt + 1;
      const exponential = Math.min(BASE_BACKOFF_MS * Math.pow(2, attempt), MAX_BACKOFF_MS);
      const jitter = Math.floor(Math.random() * 300);
      const delayMs = exponential + jitter;

      setConnectionStatus('reconnecting');
      setRetryDelaySec(Math.max(1, Math.round(delayMs / 1000)));

      reconnectTimerRef.current = window.setTimeout(() => {
        reconnectTimerRef.current = null;
        if (disposedRef.current) return;
        void (async () => {
          const updated = await refreshMatchSummary(matchId);
          if (disposedRef.current) return;
          if (!updated) {
            scheduleReconnect(matchId);
            return;
          }
          connectWebSocketRef.current(updated.id);
        })();
      }, delayMs);
    },
    [clearReconnectTimer, refreshMatchSummary],
  );

  const connectWebSocket = useCallback(
    (matchId: string) => {
      if (disposedRef.current) return;
      clearReconnectTimer();

      if (wsRef.current) {
        const previous = wsRef.current;
        wsRef.current = null;
        previous.onopen = null;
        previous.onmessage = null;
        previous.onerror = null;
        previous.onclose = null;
        previous.close();
      }

      setConnectionStatus(retryAttemptRef.current > 0 ? 'reconnecting' : 'connecting');

      const url = buildWebSocketUrl(matchId, lastSeqRef.current);
      const ws = new WebSocket(url);
      wsRef.current = ws;

      ws.onopen = () => {
        if (disposedRef.current || wsRef.current !== ws) {
          ws.close();
          return;
        }
        retryAttemptRef.current = 0;
        setRetryDelaySec(null);
        setConnectionStatus('connected');
        setIsOfflineView(false);
        setError(null);
      };

      ws.onmessage = (event) => {
        if (disposedRef.current || wsRef.current !== ws) return;
        let parsed: WsBallMessage | WsCommentaryMessage | WsInningsSummaryMessage;
        try {
          parsed = JSON.parse(String(event.data)) as
            | WsBallMessage
            | WsCommentaryMessage
            | WsInningsSummaryMessage;
        } catch {
          return;
        }

        if (parsed?.type === 'commentary' && Number.isInteger(parsed.ballSeq)) {
          setBalls((prev) => {
            const next = prev.map((b) =>
              b.seq === parsed.ballSeq
                ? { ...b, commentary: parsed.commentary, aiEnhanced: parsed.aiGenerated }
                : b,
            );
            ballsRef.current = next;
            if (matchRef.current) {
              persistSnapshot(matchRef.current, next);
            }
            return next;
          });
          return;
        }

        if (parsed?.type === 'innings_summary' && parsed.summary) {
          setLiveSummary(parsed.summary);
          return;
        }

        if (parsed?.type !== 'ball' || !Number.isInteger(parsed.seq)) {
          return;
        }

        if (parsed.seq <= lastSeqRef.current) {
          return;
        }

        lastSeqRef.current = parsed.seq;
        setLastSeq(parsed.seq);
        setBalls((prev) => {
          if (prev.some((b) => b.seq === parsed.seq)) {
            return prev;
          }
          const next = [parsed, ...prev];
          next.sort((a, b) => b.seq - a.seq);
          const trimmed = next.slice(0, MAX_DISPLAY_BALLS);
          ballsRef.current = trimmed;
          if (matchRef.current) {
            persistSnapshot(matchRef.current, trimmed);
          }
          return trimmed;
        });

        scheduleScoreboardRefresh();
      };

      ws.onerror = () => {
        if (disposedRef.current || wsRef.current !== ws) return;
        if (typeof navigator !== 'undefined' && navigator.onLine === false) {
          setIsOfflineView(true);
          return;
        }
        setError('Live stream connection interrupted.');
      };

      ws.onclose = () => {
        if (disposedRef.current || wsRef.current !== ws) return;
        wsRef.current = null;
        if (typeof navigator !== 'undefined' && navigator.onLine === false) {
          setIsOfflineView(true);
          setConnectionStatus('disconnected');
          return;
        }
        scheduleReconnect(matchId);
      };
    },
    [clearReconnectTimer, persistSnapshot, scheduleReconnect, scheduleScoreboardRefresh],
  );

  useEffect(() => {
    connectWebSocketRef.current = connectWebSocket;
  }, [connectWebSocket]);

  useEffect(() => {
    if (typeof window === 'undefined' || typeof window.matchMedia !== 'function') {
      return;
    }
    const mq = window.matchMedia('(min-width: 768px)');
    const handleChange = (event: MediaQueryListEvent) => {
      setIsDesktop(event.matches);
    };
    setIsDesktop(mq.matches);
    if (typeof mq.addEventListener === 'function') {
      mq.addEventListener('change', handleChange);
      return () => mq.removeEventListener('change', handleChange);
    }
    mq.addListener(handleChange);
    return () => mq.removeListener(handleChange);
  }, []);

  const bootstrap = useCallback(async () => {
    setError(null);
    setLoading(true);
    setConnectionStatus('connecting');
    retryAttemptRef.current = 0;
    setRetryDelaySec(null);

    const selected = await refreshMatchSummary(matchIdRef.current);
    if (disposedRef.current) return;
    if (!selected) {
      setConnectionStatus('disconnected');
      return;
    }
    connectWebSocket(selected.id);
  }, [connectWebSocket, refreshMatchSummary]);

  useEffect(() => {
    disposedRef.current = false;
    void bootstrap();

    const handleOffline = () => {
      if (disposedRef.current) return;
      clearReconnectTimer();
      if (wsRef.current) {
        const current = wsRef.current;
        wsRef.current = null;
        current.onopen = null;
        current.onmessage = null;
        current.onerror = null;
        current.onclose = null;
        current.close();
      }
      setIsOfflineView(true);
      setConnectionStatus('disconnected');
      if (!matchRef.current) {
        applyOfflineSnapshot();
      } else {
        setError(null);
      }
    };

    const handleOnline = () => {
      if (disposedRef.current) return;
      setIsOfflineView(false);
      retryAttemptRef.current = 0;
      setRetryDelaySec(null);
      if (matchIdRef.current) {
        void (async () => {
          const updated = await refreshMatchSummary(matchIdRef.current);
          if (disposedRef.current) return;
          if (updated) {
            connectWebSocketRef.current(updated.id);
          }
        })();
      } else {
        void bootstrap();
      }
    };

    window.addEventListener('offline', handleOffline);
    window.addEventListener('online', handleOnline);

    return () => {
      disposedRef.current = true;
      window.removeEventListener('offline', handleOffline);
      window.removeEventListener('online', handleOnline);
      clearReconnectTimer();
      clearScoreboardTimer();
      if (wsRef.current) {
        const current = wsRef.current;
        wsRef.current = null;
        current.onopen = null;
        current.onmessage = null;
        current.onerror = null;
        current.onclose = null;
        current.close();
      }
    };
  }, [applyOfflineSnapshot, bootstrap, clearReconnectTimer, clearScoreboardTimer, refreshMatchSummary]);

  function handleReconnectNow() {
    retryAttemptRef.current = 0;
    setRetryDelaySec(null);
    if (matchIdRef.current) {
      void (async () => {
        const updated = await refreshMatchSummary(matchIdRef.current);
        if (disposedRef.current) return;
        if (updated) {
          connectWebSocket(updated.id);
        } else {
          setConnectionStatus('disconnected');
        }
      })();
    } else {
      void bootstrap();
    }
  }

  async function handleAdminSimulate() {
    if (!auth || !match) return;
    setSimulating(true);
    setSimMessage(null);
    try {
      const res = await simulateMatch(match.id, auth.token);
      setSimMessage({ kind: 'ok', text: res.message });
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

  const hasMoreBalls = balls.length > INITIAL_VISIBLE_BALLS;
  const visibleBalls = useMemo(
    () => (showAllBalls ? balls : balls.slice(0, INITIAL_VISIBLE_BALLS)),
    [balls, showAllBalls],
  );
  const groupedVisibleBalls = useMemo(
    () => groupBallsByOver(visibleBalls, balls),
    [visibleBalls, balls],
  );

  function selectMobileTab(next: MobileTab, focus = false) {
    setActiveMobileTab(next);
    if (focus) {
      mobileTabRefs.current[next]?.focus();
    }
  }

  function handleMobileTabKeyDown(event: React.KeyboardEvent<HTMLDivElement>) {
    const currentIndex = MOBILE_TABS.findIndex((tab) => tab.id === activeMobileTab);
    if (currentIndex === -1) return;

    let nextIndex: number | null = null;
    if (event.key === 'ArrowRight') {
      nextIndex = (currentIndex + 1) % MOBILE_TABS.length;
    } else if (event.key === 'ArrowLeft') {
      nextIndex = (currentIndex - 1 + MOBILE_TABS.length) % MOBILE_TABS.length;
    } else if (event.key === 'Home') {
      nextIndex = 0;
    } else if (event.key === 'End') {
      nextIndex = MOBILE_TABS.length - 1;
    }

    if (nextIndex !== null) {
      event.preventDefault();
      selectMobileTab(MOBILE_TABS[nextIndex].id, true);
    }
  }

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
          onClick={handleReconnectNow}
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
  const connBadge = isOfflineView
    ? {
        label: 'Offline',
        dotClass: 'bg-amber-400',
        badgeClass: 'bg-amber-500/15 text-amber-300 ring-1 ring-amber-500/30',
      }
    : connectionBadge(connectionStatus, retryDelaySec);
  const latestBall = balls[0] ?? null;
  const scoreAnnouncement =
    sb.result
      ? `${sb.result}.`
      : sb.status === 'INNINGS_BREAK' && sb.target !== null
        ? `Innings break. ${match.teamTwo} need ${sb.target} runs to win.`
        : `${sb.battingTeam} ${sb.runs} for ${sb.wickets} in ${sb.overs} overs.${
            latestBall ? ` Latest ball ${latestBall.overDisplay}: ${latestBall.commentary}` : ''
          }`;

  return (
    <div className="space-y-4">
      <p className="sr-only" aria-live="polite" aria-atomic="true">
        {scoreAnnouncement}
      </p>

      {isOfflineView && (
        <div
          role="status"
          aria-live="polite"
          data-testid="offline-banner"
          className="flex flex-wrap items-center justify-between gap-2 rounded-xl border border-amber-500/40 bg-amber-950/35 px-4 py-2.5 text-xs text-amber-200 sm:text-sm"
        >
          <span className="flex items-center gap-2 font-medium">
            <span className="h-2 w-2 shrink-0 rounded-full bg-amber-400" aria-hidden="true" />
            <span>
              Offline, last updated{' '}
              <span className="font-semibold text-amber-100">
                {lastUpdatedAt ? formatLastUpdated(lastUpdatedAt) : 'previously'}
              </span>
            </span>
          </span>
          <button
            type="button"
            onClick={handleReconnectNow}
            className="shrink-0 rounded-lg bg-amber-500/20 px-2.5 py-1 text-xs font-semibold text-amber-100 ring-1 ring-amber-400/40 transition hover:bg-amber-500/30"
          >
            Retry
          </button>
        </div>
      )}

      {error && !isOfflineView && (
        <div
          role="alert"
          aria-live="assertive"
          className="flex flex-wrap items-center justify-between gap-2 rounded-xl border border-rose-500/40 bg-rose-950/40 px-4 py-3 text-sm text-rose-200"
        >
          <span className="min-w-0 break-words">Connection issue: {error}</span>
          <button
            type="button"
            onClick={handleReconnectNow}
            className="shrink-0 rounded-lg bg-rose-500/20 px-3 py-1 text-xs font-semibold text-rose-100 ring-1 ring-rose-400/40 hover:bg-rose-500/30"
          >
            Reconnect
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
              <div className="flex flex-wrap gap-1.5" role="list" aria-label={`Deliveries in over ${currentOverBalls[0].over + 1}`}>
                {currentOverBalls.map((ball) => {
                  const style = deliveryBadge(ball);
                  return (
                    <span
                      key={ball.seq}
                      role="listitem"
                      aria-label={`Over ${ball.overDisplay}: ${ball.commentary}`}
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

          {/* Wicket Push Alerts Opt-in / Unsubscribe */}
          <div className="mt-4">
            <WicketAlertsButton matchId={match.id} disabled={isOfflineView} />
          </div>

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
                  role={simMessage.kind === 'error' ? 'alert' : 'status'}
                  aria-live={simMessage.kind === 'error' ? 'assertive' : 'polite'}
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

      {/* Mobile Tabs (hidden on md+ where all sections stay visible) */}
      <div
        role="tablist"
        aria-label="Match sections"
        onKeyDown={handleMobileTabKeyDown}
        className="flex items-center gap-1 rounded-2xl border border-slate-800 bg-slate-900/95 p-1 shadow-lg md:hidden"
      >
        {MOBILE_TABS.map((tab) => {
          const isActive = activeMobileTab === tab.id;
          return (
            <button
              key={tab.id}
              ref={(el) => {
                mobileTabRefs.current[tab.id] = el;
              }}
              type="button"
              role="tab"
              id={`mobile-tab-${tab.id}`}
              aria-selected={isActive}
              aria-controls={`mobile-panel-${tab.id}`}
              tabIndex={isActive ? 0 : -1}
              onClick={() => selectMobileTab(tab.id)}
              className={`inline-flex min-h-[40px] min-w-0 flex-1 items-center justify-center gap-1.5 whitespace-nowrap rounded-xl px-2 py-2 text-xs font-bold transition ${
                isActive
                  ? 'bg-emerald-500 text-slate-950 shadow-sm'
                  : 'text-slate-300 hover:bg-slate-800/70 hover:text-white'
              }`}
            >
              {tab.id === 'live' && (
                <span
                  className={`h-1.5 w-1.5 shrink-0 rounded-full ${
                    isActive
                      ? 'bg-slate-950'
                      : isOfflineView
                        ? 'bg-amber-400'
                        : connectionStatus === 'connected'
                          ? 'bg-emerald-400'
                          : 'bg-slate-500'
                  }`}
                  aria-hidden="true"
                />
              )}
              <span>{tab.label}</span>
            </button>
          );
        })}
      </div>

      {/* Live Tab Panel (kept mounted; hidden with CSS when inactive on mobile) */}
      <div
        id="mobile-panel-live"
        role={isDesktop ? undefined : 'tabpanel'}
        aria-labelledby={isDesktop ? undefined : 'mobile-tab-live'}
        tabIndex={isDesktop ? undefined : 0}
        className={`space-y-4 ${activeMobileTab === 'live' ? 'block' : 'hidden md:block'}`}
      >
        {/* Ball-by-Ball Feed */}
        <section
          aria-label="Ball-by-ball feed"
          className="rounded-2xl border border-slate-800 bg-slate-900/95 p-4 shadow-xl sm:p-6"
        >
          <div className="flex flex-wrap items-center justify-between gap-2">
            <div className="flex items-center gap-2">
              <h2 className="text-base font-bold text-white sm:text-lg">Ball-by-ball</h2>
              <span
                aria-live="polite"
                className={`inline-flex items-center gap-1.5 rounded-full px-2 py-0.5 text-[11px] font-semibold ${connBadge.badgeClass}`}
              >
                <span className={`h-1.5 w-1.5 rounded-full ${connBadge.dotClass}`} aria-hidden="true" />
                {connBadge.label}
              </span>
            </div>
            <span className="text-xs text-slate-400 tabular-nums">
              {balls.length === 0
                ? `Last seq #${lastSeq}`
                : hasMoreBalls && !showAllBalls
                  ? `Latest ${visibleBalls.length} of ${balls.length} · #${lastSeq}`
                  : `${balls.length} balls · #${lastSeq}`}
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
            <>
              <div id="ball-by-ball-groups" className="mt-4 space-y-3">
                {groupedVisibleBalls.map((group) => {
                  const isPartial = group.totalKnownInOver > group.balls.length;
                  return (
                    <section
                      key={group.key}
                      aria-label={`Cycle ${group.cycle} Innings ${group.innings} Over ${group.over + 1}`}
                      className="overflow-hidden rounded-xl border border-slate-800/90 bg-slate-950/45"
                    >
                      <header className="flex flex-wrap items-center justify-between gap-2 border-b border-slate-800/80 bg-slate-950/80 px-3 py-2">
                        <div className="flex min-w-0 items-center gap-2">
                          <h3 className="text-xs font-bold text-white sm:text-sm">
                            Over {group.over + 1}
                          </h3>
                          <span className="rounded bg-slate-800/90 px-1.5 py-0.5 text-[10px] font-medium text-slate-300">
                            C{group.cycle} · Inn {group.innings}
                          </span>
                        </div>
                        <p className="text-[11px] font-medium text-slate-400 tabular-nums">
                          {group.runs} {group.runs === 1 ? 'run' : 'runs'}
                          {group.wickets > 0 && (
                            <span className="text-rose-300">
                              {' '}· {group.wickets} {group.wickets === 1 ? 'wkt' : 'wkts'}
                            </span>
                          )}
                          {isPartial && (
                            <span className="text-slate-500">
                              {' '}· {group.balls.length}/{group.totalKnownInOver} shown
                            </span>
                          )}
                        </p>
                      </header>

                      <ul className="divide-y divide-slate-800/70 px-3">
                        {group.balls.map((ball) => {
                          const badgeStyle = deliveryBadge(ball);
                          const extra = extraLabel(ball);
                          return (
                            <li
                              key={ball.seq}
                              className="flex items-start gap-3 py-3 first:pt-2.5 last:pb-2.5"
                            >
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
                                  <span className="font-semibold text-emerald-300">
                                    {ball.batter}
                                  </span>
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

                                <p className="mt-1 break-words text-sm leading-snug text-slate-200">
                                  {ball.commentary}
                                  {ball.aiEnhanced && (
                                    <span className="ml-1.5 inline-flex items-center rounded bg-violet-500/15 px-1.5 py-0.5 text-[9px] font-semibold uppercase tracking-wide text-violet-300 ring-1 ring-violet-500/30">
                                      AI
                                    </span>
                                  )}
                                </p>

                                <div className="mt-1.5 flex flex-wrap items-center gap-x-3 gap-y-1 text-[11px] text-slate-500">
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
                    </section>
                  );
                })}
              </div>

              {hasMoreBalls && (
                <div className="mt-3 flex justify-center">
                  <button
                    type="button"
                    aria-expanded={showAllBalls}
                    aria-controls="ball-by-ball-groups"
                    onClick={() => setShowAllBalls((prev) => !prev)}
                    className="inline-flex min-h-[40px] w-full items-center justify-center gap-1.5 rounded-xl border border-slate-700 bg-slate-950/80 px-4 py-2 text-xs font-semibold text-slate-200 transition hover:border-emerald-500/50 hover:text-emerald-200 sm:w-auto"
                  >
                    {showAllBalls ? (
                      <span>Show less</span>
                    ) : (
                      <>
                        <span>Show more</span>
                        <span className="text-slate-400 tabular-nums">
                          ({balls.length - INITIAL_VISIBLE_BALLS})
                        </span>
                      </>
                    )}
                  </button>
                </div>
              )}
            </>
          )}
        </section>

        {/* Innings Recap (AI 3 Highlights) */}
        <InningsSummaryCard
          matchId={match.id}
          currentCycle={sb.cycle}
          liveSummary={liveSummary}
        />

        {/* Ask Match AI (DB-grounded Q&A) */}
        <AskMatchPanel
          matchId={match.id}
          auth={auth}
          onRequestSignIn={onRequestSignIn}
        />
      </div>

      {/* Predict Tab Panel (kept mounted; hidden with CSS when inactive on mobile) */}
      <div
        id="mobile-panel-predict"
        role={isDesktop ? undefined : 'tabpanel'}
        aria-labelledby={isDesktop ? undefined : 'mobile-tab-predict'}
        tabIndex={isDesktop ? undefined : 0}
        className={activeMobileTab === 'predict' ? 'block' : 'hidden md:block'}
      >
        <PredictionsPanel
          match={match}
          latestBall={balls[0] ?? null}
          auth={auth}
          onRequestSignIn={onRequestSignIn}
        />
      </div>

      {/* Chat Tab Panel (kept mounted; hidden with CSS when inactive on mobile) */}
      <div
        id="mobile-panel-chat"
        role={isDesktop ? undefined : 'tabpanel'}
        aria-labelledby={isDesktop ? undefined : 'mobile-tab-chat'}
        tabIndex={isDesktop ? undefined : 0}
        className={activeMobileTab === 'chat' ? 'block' : 'hidden md:block'}
      >
        <FanChatPanel
          matchId={match.id}
          auth={auth}
          onRequestSignIn={onRequestSignIn}
          isVisible={isDesktop || activeMobileTab === 'chat'}
        />
      </div>
    </div>
  );
}
