import type { BallEvent, MatchSummary } from '../types/match';

export const OFFLINE_SNAPSHOT_KEY = 'krikbuzz_offline_snapshot';
export const MAX_OFFLINE_BALLS = 50;

export interface OfflineMatchSnapshot {
  match: MatchSummary;
  balls: BallEvent[];
  updatedAt: string;
}

function isValidMatchSummary(value: unknown): value is MatchSummary {
  if (!value || typeof value !== 'object') return false;
  const candidate = value as Partial<MatchSummary>;
  return (
    typeof candidate.id === 'string' &&
    typeof candidate.teamOne === 'string' &&
    typeof candidate.teamTwo === 'string' &&
    candidate.scoreboard !== null &&
    typeof candidate.scoreboard === 'object'
  );
}

/**
 * Persists strictly public scorecard and recent ball data for offline reading.
 * Never stores auth tokens, user details, chat messages, or predictions.
 */
export function saveOfflineSnapshot(
  match: MatchSummary,
  balls: BallEvent[],
  updatedAt: string = new Date().toISOString(),
): void {
  try {
    const payload: OfflineMatchSnapshot = {
      match,
      balls: balls.slice(0, MAX_OFFLINE_BALLS),
      updatedAt,
    };
    localStorage.setItem(OFFLINE_SNAPSHOT_KEY, JSON.stringify(payload));
  } catch {
    // Ignore storage quota / privacy mode errors cleanly.
  }
}

export function loadOfflineSnapshot(): OfflineMatchSnapshot | null {
  try {
    const raw = localStorage.getItem(OFFLINE_SNAPSHOT_KEY);
    if (!raw) return null;
    const parsed = JSON.parse(raw) as Partial<OfflineMatchSnapshot>;
    if (!isValidMatchSummary(parsed.match) || typeof parsed.updatedAt !== 'string') {
      return null;
    }
    const balls = Array.isArray(parsed.balls)
      ? parsed.balls.filter(
          (b): b is BallEvent =>
            Boolean(b) && typeof b === 'object' && typeof (b as BallEvent).seq === 'number',
        )
      : [];
    return {
      match: parsed.match,
      balls: balls.slice(0, MAX_OFFLINE_BALLS),
      updatedAt: parsed.updatedAt,
    };
  } catch {
    return null;
  }
}

export function formatLastUpdated(isoTimestamp: string): string {
  const date = new Date(isoTimestamp);
  if (Number.isNaN(date.getTime())) {
    return 'unknown time';
  }
  const now = new Date();
  const sameDay =
    date.getFullYear() === now.getFullYear() &&
    date.getMonth() === now.getMonth() &&
    date.getDate() === now.getDate();

  if (sameDay) {
    return date.toLocaleTimeString([], { hour: 'numeric', minute: '2-digit' });
  }
  return date.toLocaleString([], {
    month: 'short',
    day: 'numeric',
    hour: 'numeric',
    minute: '2-digit',
  });
}
