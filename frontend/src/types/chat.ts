export interface ChatMessage {
  id: number;
  matchId: string;
  userId: number | null;
  senderName: string;
  text: string;
  createdAt: string;
}

export interface ChatHistoryResponse {
  matchId: string;
  messages: ChatMessage[];
}

export interface WsChatMessage extends ChatMessage {
  type: 'chat';
}
