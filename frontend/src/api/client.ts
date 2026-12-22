import {
  ApiError,
  type ApiErrorBody,
  type AuthResponse,
  type HealthResponse,
  type SimulateResponse,
} from '../types/auth';
import type { BallsResponse, MatchesResponse } from '../types/match';

async function requestJson<T>(url: string, options: RequestInit = {}): Promise<T> {
  const response = await fetch(url, {
    ...options,
    headers: {
      'Content-Type': 'application/json',
      ...options.headers,
    },
  });

  const raw = await response.text();
  let parsed: unknown = null;
  if (raw) {
    try {
      parsed = JSON.parse(raw);
    } catch {
      parsed = null;
    }
  }

  if (!response.ok) {
    const body = (parsed ?? {}) as ApiErrorBody;
    throw new ApiError(
      response.status,
      body.message || raw || `Request failed (${response.status})`,
      body.error,
      body.fields,
    );
  }

  return parsed as T;
}

export function checkHealth(): Promise<HealthResponse> {
  return requestJson<HealthResponse>('/api/health');
}

export function fetchMatches(): Promise<MatchesResponse> {
  return requestJson<MatchesResponse>('/api/matches');
}

export function fetchBallsSince(matchId: string, since: number): Promise<BallsResponse> {
  return requestJson<BallsResponse>(
    `/api/matches/${encodeURIComponent(matchId)}/balls?since=${encodeURIComponent(String(since))}`,
  );
}

export function signup(payload: {
  email: string;
  password: string;
  name: string;
}): Promise<AuthResponse> {
  return requestJson<AuthResponse>('/api/auth/signup', {
    method: 'POST',
    body: JSON.stringify(payload),
  });
}

export function login(payload: { email: string; password: string }): Promise<AuthResponse> {
  return requestJson<AuthResponse>('/api/auth/login', {
    method: 'POST',
    body: JSON.stringify(payload),
  });
}

export function simulateMatch(matchId: string, token: string): Promise<SimulateResponse> {
  return requestJson<SimulateResponse>(`/api/matches/${encodeURIComponent(matchId)}/simulate`, {
    method: 'POST',
    headers: {
      Authorization: `Bearer ${token}`,
    },
  });
}
