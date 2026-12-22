import type { BallEvent } from './match';

export type Role = 'FAN' | 'ADMIN';

export interface AuthUser {
  id: number;
  email: string;
  name: string;
  role: Role;
}

export interface AuthResponse {
  token: string;
  user: AuthUser;
}

export interface HealthResponse {
  status: string;
}

export interface SimulateResponse {
  status: string;
  matchId: string;
  message: string;
  ball?: BallEvent;
}

export interface ApiErrorBody {
  error?: string;
  message?: string;
  fields?: Record<string, string>;
}

export class ApiError extends Error {
  status: number;
  code?: string;
  fields?: Record<string, string>;

  constructor(status: number, message: string, code?: string, fields?: Record<string, string>) {
    super(message);
    this.name = 'ApiError';
    this.status = status;
    this.code = code;
    this.fields = fields;
  }
}
