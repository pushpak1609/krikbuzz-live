import {
  ApiError,
  type ApiErrorBody,
  type AuthResponse,
  type HealthResponse,
  type SimulateResponse,
} from '../types/auth';
import type { BallsResponse, MatchesResponse } from '../types/match';
import type { AskQuestionResponse, InningsSummariesResponse } from '../types/ai';
import type { ChatHistoryResponse, ChatMessage } from '../types/chat';
import type {
  LeaderboardResponse,
  MyPredictionsResponse,
  PredictionBucket,
  PredictionRecord,
} from '../types/prediction';

async function requestJsonWithResponse<T>(
  url: string,
  options: RequestInit = {},
): Promise<{ data: T; response: Response }> {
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

  return { data: parsed as T, response };
}

async function requestJson<T>(url: string, options: RequestInit = {}): Promise<T> {
  const { data } = await requestJsonWithResponse<T>(url, options);
  return data;
}

export function checkHealth(): Promise<HealthResponse> {
  return requestJson<HealthResponse>('/api/health');
}

export function fetchMatches(): Promise<MatchesResponse> {
  return requestJson<MatchesResponse>('/api/matches');
}

export async function fetchMatchesWithMeta(): Promise<{
  data: MatchesResponse;
  fromOfflineCache: boolean;
}> {
  const { data, response } = await requestJsonWithResponse<MatchesResponse>('/api/matches');
  return {
    data,
    fromOfflineCache: response.headers.get('X-Krikbuzz-Offline-Cache') === 'true',
  };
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

export function createPrediction(
  matchId: string,
  token: string,
  payload: { innings: number; over: number; bucket: PredictionBucket },
): Promise<PredictionRecord> {
  return requestJson<PredictionRecord>(`/api/matches/${encodeURIComponent(matchId)}/predictions`, {
    method: 'POST',
    headers: {
      Authorization: `Bearer ${token}`,
    },
    body: JSON.stringify(payload),
  });
}

export function fetchMyPredictions(
  matchId: string,
  token: string,
): Promise<MyPredictionsResponse> {
  return requestJson<MyPredictionsResponse>(`/api/matches/${encodeURIComponent(matchId)}/predictions`, {
    headers: {
      Authorization: `Bearer ${token}`,
    },
  });
}

export function fetchLeaderboard(matchId: string, cycle?: number): Promise<LeaderboardResponse> {
  const qs = cycle ? `?cycle=${encodeURIComponent(String(cycle))}` : '';
  return requestJson<LeaderboardResponse>(
    `/api/matches/${encodeURIComponent(matchId)}/leaderboard${qs}`,
  );
}

export function fetchChatHistory(matchId: string, limit = 50): Promise<ChatHistoryResponse> {
  return requestJson<ChatHistoryResponse>(
    `/api/matches/${encodeURIComponent(matchId)}/chat?limit=${encodeURIComponent(String(limit))}`,
  );
}

export function sendChatMessage(
  matchId: string,
  token: string,
  text: string,
): Promise<ChatMessage> {
  return requestJson<ChatMessage>(`/api/matches/${encodeURIComponent(matchId)}/chat`, {
    method: 'POST',
    headers: {
      Authorization: `Bearer ${token}`,
    },
    body: JSON.stringify({ text }),
  });
}

export function askMatchQuestion(
  matchId: string,
  token: string,
  question: string,
): Promise<AskQuestionResponse> {
  return requestJson<AskQuestionResponse>(`/api/matches/${encodeURIComponent(matchId)}/ask`, {
    method: 'POST',
    headers: {
      Authorization: `Bearer ${token}`,
    },
    body: JSON.stringify({ question }),
  });
}

export function fetchInningsSummaries(
  matchId: string,
  cycle?: number,
): Promise<InningsSummariesResponse> {
  const qs = cycle ? `?cycle=${encodeURIComponent(String(cycle))}` : '';
  return requestJson<InningsSummariesResponse>(
    `/api/matches/${encodeURIComponent(matchId)}/summaries${qs}`,
  );
}

export interface PushPublicKeyResponse {
  enabled: boolean;
  publicKey: string | null;
}

export interface PushSubscriptionStatusResponse {
  subscribed: boolean;
  matchId: string;
}

export function fetchPushPublicKey(): Promise<PushPublicKeyResponse> {
  return requestJson<PushPublicKeyResponse>('/api/push/public-key');
}

export function subscribeToWicketPush(
  matchId: string,
  payload: { endpoint: string; keys: { p256dh: string; auth: string } },
): Promise<PushSubscriptionStatusResponse> {
  return requestJson<PushSubscriptionStatusResponse>(
    `/api/matches/${encodeURIComponent(matchId)}/push-subscriptions`,
    {
      method: 'POST',
      body: JSON.stringify(payload),
    },
  );
}

export function unsubscribeFromWicketPush(
  matchId: string,
  endpoint: string,
): Promise<PushSubscriptionStatusResponse> {
  return requestJson<PushSubscriptionStatusResponse>(
    `/api/matches/${encodeURIComponent(matchId)}/push-subscriptions`,
    {
      method: 'DELETE',
      body: JSON.stringify({ endpoint }),
    },
  );
}
