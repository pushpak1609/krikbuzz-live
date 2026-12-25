export type MatchStatus = 'WAITING' | 'LIVE' | 'INNINGS_BREAK' | 'COMPLETED';

export interface InningsSummary {
  innings: number;
  battingTeam: string;
  bowlingTeam: string;
  runs: number;
  wickets: number;
  legalBalls: number;
  overs: string;
  runRate: number;
}

export interface Scoreboard {
  cycle: number;
  innings: number;
  battingTeam: string;
  bowlingTeam: string;
  runs: number;
  wickets: number;
  legalBalls: number;
  overs: string;
  totalOvers: number;
  runRate: number;
  target: number | null;
  requiredRunRate: number | null;
  runsRequired: number | null;
  ballsRemaining: number;
  striker: string;
  nonStriker: string;
  bowler: string;
  status: MatchStatus;
  result: string | null;
  lastSeq: number;
  firstInnings: InningsSummary | null;
  secondInnings: InningsSummary | null;
  currentOverNo: number;
  currentOverStarted: boolean;
}

export interface MatchSummary {
  id: string;
  teamOne: string;
  teamTwo: string;
  totalOvers: number;
  currentCycle: number;
  lastSeq: number;
  scoreboard: Scoreboard;
}

export interface MatchesResponse {
  matches: MatchSummary[];
}

export interface BallEvent {
  seq: number;
  cycle: number;
  innings: number;
  over: number;
  ballInOver: number;
  overDisplay: string;
  batter: string;
  nonStriker: string;
  bowler: string;
  runs: number;
  extras: number;
  extraType: 'WIDE' | 'NO_BALL' | 'BYE' | 'LEG_BYE' | null;
  isLegal: boolean;
  isWicket: boolean;
  wicketType: string | null;
  dismissedPlayer: string | null;
  commentary: string;
  aiEnhanced?: boolean;
  createdAt: string;
}

export interface BallsResponse {
  balls: BallEvent[];
}

export interface WsBallMessage extends BallEvent {
  type: 'ball';
  matchId: string;
}

export type ConnectionStatus = 'connecting' | 'connected' | 'reconnecting' | 'disconnected';
