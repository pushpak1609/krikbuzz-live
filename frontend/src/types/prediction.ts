export type PredictionBucket = '0-5' | '6-10' | '11+';

export const PREDICTION_BUCKETS: ReadonlyArray<{
  value: PredictionBucket;
  label: string;
  hint: string;
}> = [
  { value: '0-5', label: '0–5', hint: 'Quiet over' },
  { value: '6-10', label: '6–10', hint: 'Par over' },
  { value: '11+', label: '11+', hint: 'Big over' },
];

export interface PredictionRecord {
  id: number;
  matchId: string;
  cycle: number;
  innings: number;
  over: number;
  bucket: PredictionBucket;
  points: number | null;
  actualRuns: number | null;
  actualBucket: PredictionBucket | null;
  status: 'PENDING' | 'SCORED';
  createdAt: string;
  scoredAt: string | null;
}

export interface MyPredictionsResponse {
  matchId: string;
  currentCycle: number;
  predictions: PredictionRecord[];
}

export interface LeaderboardEntry {
  rank: number;
  userId: number;
  name: string;
  points: number;
  predictionsScored: number;
  exactHits: number;
  neighbourHits: number;
}

export interface LeaderboardResponse {
  matchId: string;
  currentCycle: number;
  cycleFilter: number | null;
  totalScoredPredictions: number;
  entries: LeaderboardEntry[];
}
