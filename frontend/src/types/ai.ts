export interface AskQuestionResponse {
  answer: string;
}

export interface InningsSummaryRecord {
  id: number;
  matchId: string;
  cycle: number;
  innings: number;
  battingTeam: string;
  bowlingTeam: string;
  runs: number;
  wickets: number;
  overs: string;
  summary: string;
  highlights: string[];
  source: 'GEMINI' | 'TEMPLATE';
  createdAt: string;
}

export interface InningsSummariesResponse {
  matchId: string;
  summaries: InningsSummaryRecord[];
}

export interface WsCommentaryMessage {
  type: 'commentary';
  matchId: string;
  ballSeq: number;
  commentary: string;
  aiGenerated: boolean;
}

export interface WsInningsSummaryMessage {
  type: 'innings_summary';
  matchId: string;
  summary: InningsSummaryRecord;
}
