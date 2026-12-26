import { type FormEvent, useCallback, useEffect, useRef, useState } from 'react';
import { fetchChatHistory, sendChatMessage } from '../api/client';
import { ApiError, type AuthResponse } from '../types/auth';
import type { ChatMessage, WsChatMessage } from '../types/chat';
import type { ConnectionStatus } from '../types/match';

interface FanChatPanelProps {
  matchId: string;
  auth: AuthResponse | null;
  onRequestSignIn: () => void;
  isVisible?: boolean;
}

const HISTORY_LIMIT = 50;
const MAX_DISPLAY_MESSAGES = 100;
const MAX_MESSAGE_LENGTH = 500;
const BASE_BACKOFF_MS = 1000;
const MAX_BACKOFF_MS = 15000;
const BOTTOM_THRESHOLD_PX = 48;
const QUICK_MESSAGES = [
  'What a shot! 🔥',
  'Big over coming!',
  'Need a wicket now!',
  "Let's go!! 🏏",
] as const;

function buildChatWebSocketUrl(matchId: string): string {
  const protocol = window.location.protocol === 'https:' ? 'wss:' : 'ws:';
  return `${protocol}//${window.location.host}/ws/chat?matchId=${encodeURIComponent(matchId)}`;
}

function mergeMessages(existing: ChatMessage[], incoming: ChatMessage[]): ChatMessage[] {
  const byId = new Map<number, ChatMessage>();
  for (const msg of existing) {
    byId.set(msg.id, msg);
  }
  for (const msg of incoming) {
    byId.set(msg.id, msg);
  }
  return Array.from(byId.values())
    .sort((a, b) => a.id - b.id)
    .slice(-MAX_DISPLAY_MESSAGES);
}

function formatTime(iso: string): string {
  const date = new Date(iso);
  if (Number.isNaN(date.getTime())) return '';
  return date.toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' });
}

function statusPill(status: ConnectionStatus): {
  label: string;
  dotClass: string;
  pillClass: string;
} {
  switch (status) {
    case 'connected':
      return {
        label: 'Live',
        dotClass: 'bg-emerald-400',
        pillClass: 'bg-emerald-500/15 text-emerald-300 ring-1 ring-emerald-500/30',
      };
    case 'reconnecting':
      return {
        label: 'Reconnecting…',
        dotClass: 'bg-amber-400 animate-pulse',
        pillClass: 'bg-amber-500/15 text-amber-300 ring-1 ring-amber-500/30',
      };
    case 'connecting':
      return {
        label: 'Connecting…',
        dotClass: 'bg-sky-400 animate-pulse',
        pillClass: 'bg-sky-500/15 text-sky-300 ring-1 ring-sky-500/30',
      };
    default:
      return {
        label: 'Offline',
        dotClass: 'bg-rose-400',
        pillClass: 'bg-rose-500/15 text-rose-300 ring-1 ring-rose-500/30',
      };
  }
}

export function FanChatPanel({
  matchId,
  auth,
  onRequestSignIn,
  isVisible = true,
}: FanChatPanelProps) {
  const [messages, setMessages] = useState<ChatMessage[]>([]);
  const [loading, setLoading] = useState(true);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [connectionStatus, setConnectionStatus] = useState<ConnectionStatus>('connecting');

  const [draft, setDraft] = useState('');
  const [inFlightCount, setInFlightCount] = useState(0);
  const [unseenCount, setUnseenCount] = useState(0);
  const [isAtBottom, setIsAtBottom] = useState(true);
  const [sendFeedback, setSendFeedback] = useState<{
    kind: 'warning' | 'error';
    text: string;
  } | null>(null);

  const listRef = useRef<HTMLDivElement | null>(null);
  const wsRef = useRef<WebSocket | null>(null);
  const reconnectTimerRef = useRef<number | null>(null);
  const retryAttemptRef = useRef(0);
  const disposedRef = useRef(false);
  const shouldStickToBottomRef = useRef(true);
  const prevLastMessageIdRef = useRef<number | null>(null);

  const clearReconnectTimer = useCallback(() => {
    if (reconnectTimerRef.current !== null) {
      window.clearTimeout(reconnectTimerRef.current);
      reconnectTimerRef.current = null;
    }
  }, []);

  const scrollToBottomIfNeeded = useCallback((force = false) => {
    const el = listRef.current;
    if (!el) return;
    if (force || shouldStickToBottomRef.current) {
      el.scrollTop = el.scrollHeight;
    }
  }, []);

  const loadHistory = useCallback(
    async (silent = false) => {
      if (!silent) {
        setLoading(true);
      }
      try {
        const res = await fetchChatHistory(matchId, HISTORY_LIMIT);
        if (disposedRef.current) return;
        setMessages((prev) => mergeMessages(prev, res.messages));
        setLoadError(null);
      } catch (err) {
        if (disposedRef.current) return;
        setLoadError(err instanceof Error ? err.message : 'Unable to load fan chat.');
      } finally {
        if (!disposedRef.current && !silent) {
          setLoading(false);
        }
      }
    },
    [matchId],
  );

  const connectChatSocketRef = useRef<() => void>(() => {});

  const scheduleReconnect = useCallback(() => {
    if (disposedRef.current) return;
    clearReconnectTimer();
    const attempt = retryAttemptRef.current;
    retryAttemptRef.current = attempt + 1;
    const delayMs =
      Math.min(BASE_BACKOFF_MS * Math.pow(2, attempt), MAX_BACKOFF_MS) +
      Math.floor(Math.random() * 300);

    setConnectionStatus('reconnecting');
    reconnectTimerRef.current = window.setTimeout(() => {
      reconnectTimerRef.current = null;
      if (disposedRef.current) return;
      void loadHistory(true);
      connectChatSocketRef.current();
    }, delayMs);
  }, [clearReconnectTimer, loadHistory]);

  const connectChatSocket = useCallback(() => {
    if (disposedRef.current) return;
    clearReconnectTimer();

    if (wsRef.current) {
      const prev = wsRef.current;
      wsRef.current = null;
      prev.onopen = null;
      prev.onmessage = null;
      prev.onerror = null;
      prev.onclose = null;
      prev.close();
    }

    setConnectionStatus(retryAttemptRef.current > 0 ? 'reconnecting' : 'connecting');
    const ws = new WebSocket(buildChatWebSocketUrl(matchId));
    wsRef.current = ws;

    ws.onopen = () => {
      if (disposedRef.current || wsRef.current !== ws) {
        ws.close();
        return;
      }
      retryAttemptRef.current = 0;
      setConnectionStatus('connected');
    };

    ws.onmessage = (event) => {
      if (disposedRef.current || wsRef.current !== ws) return;
      let parsed: WsChatMessage;
      try {
        parsed = JSON.parse(String(event.data)) as WsChatMessage;
      } catch {
        return;
      }
      if (parsed?.type !== 'chat' || typeof parsed.id !== 'number') {
        return;
      }
      setMessages((prev) => mergeMessages(prev, [parsed]));
    };

    ws.onerror = () => {
      if (disposedRef.current || wsRef.current !== ws) return;
      setConnectionStatus('reconnecting');
    };

    ws.onclose = () => {
      if (disposedRef.current || wsRef.current !== ws) return;
      wsRef.current = null;
      scheduleReconnect();
    };
  }, [clearReconnectTimer, matchId, scheduleReconnect]);

  useEffect(() => {
    connectChatSocketRef.current = connectChatSocket;
  }, [connectChatSocket]);

  useEffect(() => {
    disposedRef.current = false;
    setMessages([]);
    setLoadError(null);
    shouldStickToBottomRef.current = true;
    prevLastMessageIdRef.current = null;
    setIsAtBottom(true);
    setUnseenCount(0);
    retryAttemptRef.current = 0;

    void loadHistory(false);
    connectChatSocket();

    return () => {
      disposedRef.current = true;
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
    };
  }, [clearReconnectTimer, connectChatSocket, loadHistory]);

  useEffect(() => {
    const latestId = messages.length > 0 ? messages[messages.length - 1].id : null;
    const prevLatestId = prevLastMessageIdRef.current;
    prevLastMessageIdRef.current = latestId;

    if (shouldStickToBottomRef.current) {
      if (isVisible) {
        scrollToBottomIfNeeded(false);
      }
      setUnseenCount(0);
    } else if (latestId !== null && prevLatestId !== null && latestId > prevLatestId) {
      const addedCount = messages.filter((msg) => msg.id > prevLatestId).length;
      if (addedCount > 0) {
        setUnseenCount((count) => count + addedCount);
      }
    }
  }, [messages, isVisible, scrollToBottomIfNeeded]);

  useEffect(() => {
    if (!isVisible || !shouldStickToBottomRef.current) return;
    const frameId = window.requestAnimationFrame(() => {
      scrollToBottomIfNeeded(false);
    });
    return () => window.cancelAnimationFrame(frameId);
  }, [isVisible, scrollToBottomIfNeeded]);

  function handleListScroll() {
    const el = listRef.current;
    if (!el || el.clientHeight === 0) return;
    const distanceFromBottom = el.scrollHeight - el.scrollTop - el.clientHeight;
    const nearBottom = distanceFromBottom < BOTTOM_THRESHOLD_PX;
    shouldStickToBottomRef.current = nearBottom;
    setIsAtBottom(nearBottom);
    if (nearBottom) {
      setUnseenCount(0);
    }
  }

  function handleJumpToLatest() {
    shouldStickToBottomRef.current = true;
    setIsAtBottom(true);
    setUnseenCount(0);
    scrollToBottomIfNeeded(true);
  }

  function handleReconnectNow() {
    retryAttemptRef.current = 0;
    void loadHistory(false);
    connectChatSocket();
  }

  async function sendMessageText(rawText: string, options?: { clearDraft?: boolean }) {
    if (!auth) {
      onRequestSignIn();
      return;
    }

    const trimmed = rawText.trim();
    if (!trimmed) return;
    const clearDraft = options?.clearDraft ?? false;

    if (clearDraft) {
      // Clear the composer immediately so fans can type and send quickly.
      setDraft('');
    }
    setSendFeedback(null);
    setInFlightCount((count) => count + 1);
    try {
      const saved = await sendChatMessage(matchId, auth.token, trimmed);
      setMessages((prev) => mergeMessages(prev, [saved]));
      shouldStickToBottomRef.current = true;
      setIsAtBottom(true);
      setUnseenCount(0);
      window.requestAnimationFrame(() => scrollToBottomIfNeeded(true));
    } catch (err) {
      if (err instanceof ApiError) {
        if (err.status === 401) {
          if (clearDraft) {
            setDraft((current) => (current ? current : trimmed));
          }
          onRequestSignIn();
        } else if (err.status === 422) {
          setSendFeedback({
            kind: 'warning',
            text: err.message || 'Message blocked by moderation and was not posted.',
          });
        } else if (err.status === 429) {
          if (clearDraft) {
            setDraft((current) => (current ? current : trimmed));
          }
          setSendFeedback({
            kind: 'warning',
            text: err.message || 'Slow down! Limit is 5 messages per 10 seconds.',
          });
        } else {
          if (clearDraft) {
            setDraft((current) => (current ? current : trimmed));
          }
          setSendFeedback({ kind: 'error', text: err.message });
        }
      } else {
        if (clearDraft) {
          setDraft((current) => (current ? current : trimmed));
        }
        setSendFeedback({
          kind: 'error',
          text: 'Could not send message. Please try again.',
        });
      }
    } finally {
      setInFlightCount((count) => Math.max(0, count - 1));
    }
  }

  function handleSubmit(event: FormEvent) {
    event.preventDefault();
    void sendMessageText(draft, { clearDraft: true });
  }

  const pill = statusPill(connectionStatus);
  const trimmedLen = draft.trim().length;

  return (
    <section
      aria-label="Live fan chat"
      className="overflow-hidden rounded-2xl border border-slate-800 bg-slate-900/95 shadow-xl"
    >
      {/* Header */}
      <div className="flex flex-wrap items-center justify-between gap-2 border-b border-slate-800/80 bg-slate-950/50 px-4 py-3 sm:px-6">
        <div className="flex items-center gap-2">
          <h2 className="text-base font-bold text-white sm:text-lg">Fan Chat</h2>
          <span
            aria-live="polite"
            className={`inline-flex items-center gap-1.5 rounded-full px-2 py-0.5 text-[11px] font-semibold ${pill.pillClass}`}
          >
            <span className={`h-1.5 w-1.5 rounded-full ${pill.dotClass}`} aria-hidden="true" />
            {pill.label}
          </span>
        </div>
        <span className="text-[11px] text-slate-400">English · Hindi · Hinglish</span>
      </div>

      {/* Messages area */}
      <div className="p-4 sm:p-6">
        {loadError && messages.length > 0 && (
          <div
            role="alert"
            className="mb-3 flex flex-wrap items-center justify-between gap-2 rounded-xl border border-rose-500/40 bg-rose-950/40 px-3 py-2 text-xs text-rose-200"
          >
            <span>Refresh issue: {loadError}</span>
            <button
              type="button"
              onClick={handleReconnectNow}
              className="rounded-lg bg-rose-500/20 px-2.5 py-1 font-semibold text-rose-100 ring-1 ring-rose-400/40 hover:bg-rose-500/30"
            >
              Retry
            </button>
          </div>
        )}

        <div className="relative">
          <div
            ref={listRef}
            onScroll={handleListScroll}
            role="log"
            aria-label="Chat messages"
            tabIndex={0}
            className="h-72 overflow-y-auto overscroll-contain rounded-xl border border-slate-800/90 bg-slate-950/60 p-3 sm:h-80"
          >
          {loading && messages.length === 0 ? (
            <div className="animate-pulse space-y-3" aria-busy="true" aria-label="Loading fan chat">
              <div className="h-12 w-3/4 rounded-xl bg-slate-800/80" />
              <div className="ml-auto h-12 w-2/3 rounded-xl bg-slate-800/60" />
              <div className="h-12 w-4/5 rounded-xl bg-slate-800/70" />
            </div>
          ) : loadError && messages.length === 0 ? (
            <div
              role="alert"
              className="flex h-full flex-col items-center justify-center px-4 text-center"
            >
              <p className="text-sm font-semibold text-rose-200">Unable to load fan chat</p>
              <p className="mt-1 text-xs text-rose-300/90">{loadError}</p>
              <button
                type="button"
                onClick={handleReconnectNow}
                className="mt-4 rounded-xl bg-rose-500 px-4 py-2 text-xs font-semibold text-white transition hover:bg-rose-400"
              >
                Retry
              </button>
            </div>
          ) : messages.length === 0 ? (
            <div className="flex h-full flex-col items-center justify-center px-4 text-center">
              <p className="text-sm font-medium text-slate-200">No messages yet</p>
              <p className="mt-1 text-xs text-slate-400">
                Be the first to cheer in English, Hindi, or Hinglish!
              </p>
            </div>
          ) : (
            <ul className="space-y-2.5">
              {messages.map((msg) => {
                const isMine = auth?.user.id !== undefined && msg.userId === auth.user.id;
                return (
                  <li
                    key={msg.id}
                    className={`flex flex-col ${isMine ? 'items-end' : 'items-start'}`}
                  >
                    <div
                      className={`max-w-[85%] rounded-2xl px-3.5 py-2 text-sm shadow-sm sm:max-w-[75%] ${
                        isMine
                          ? 'rounded-br-sm bg-emerald-500/20 text-emerald-50 ring-1 ring-emerald-500/35'
                          : 'rounded-bl-sm bg-slate-800/90 text-slate-100 ring-1 ring-slate-700/70'
                      }`}
                    >
                      <div className="flex items-baseline justify-between gap-3">
                        <span
                          className={`truncate text-[11px] font-bold ${
                            isMine ? 'text-emerald-300' : 'text-sky-300'
                          }`}
                        >
                          {isMine ? 'You' : msg.senderName}
                        </span>
                        <span className="shrink-0 text-[10px] text-slate-400 tabular-nums">
                          {formatTime(msg.createdAt)}
                        </span>
                      </div>
                      <p className="mt-0.5 break-words whitespace-pre-wrap leading-snug">
                        {msg.text}
                      </p>
                    </div>
                  </li>
                );
              })}
            </ul>
          )}
          </div>

          {!isAtBottom && unseenCount > 0 && (
            <button
              type="button"
              onClick={handleJumpToLatest}
              className="absolute bottom-2.5 left-1/2 -translate-x-1/2 rounded-full border border-emerald-400/50 bg-slate-900/95 px-3 py-1 text-[11px] font-semibold text-emerald-200 shadow-lg backdrop-blur transition hover:bg-slate-800"
            >
              {unseenCount === 1 ? '1 new message ↓' : `${unseenCount} new messages ↓`}
            </button>
          )}
        </div>

        {/* Quick message buttons */}
        <div
          role="group"
          aria-label="Quick chat messages"
          className="mt-3 grid grid-cols-2 gap-1.5 sm:flex sm:flex-wrap"
        >
          {QUICK_MESSAGES.map((text) => (
            <button
              key={text}
              type="button"
              onClick={() => void sendMessageText(text, { clearDraft: false })}
              aria-busy={inFlightCount > 0}
              className="min-h-[36px] min-w-0 truncate rounded-lg border border-slate-700/80 bg-slate-950/80 px-2.5 py-1.5 text-xs font-medium text-slate-200 transition hover:border-emerald-500/50 hover:text-emerald-200"
            >
              {text}
            </button>
          ))}
        </div>

        {/* Send feedback */}
        {sendFeedback && (
          <div
            role="alert"
            className={`mt-3 rounded-xl px-3.5 py-2.5 text-xs font-medium ${
              sendFeedback.kind === 'warning'
                ? 'border border-amber-500/35 bg-amber-500/10 text-amber-200'
                : 'border border-rose-500/40 bg-rose-950/40 text-rose-200'
            }`}
          >
            {sendFeedback.text}
          </div>
        )}

        {/* Composer */}
        {auth ? (
          <form onSubmit={(e) => void handleSubmit(e)} className="mt-3 space-y-1.5">
            <label htmlFor="fan-chat-input" className="sr-only">
              Chat message
            </label>
            <div className="flex items-end gap-2">
              <textarea
                id="fan-chat-input"
                rows={1}
                value={draft}
                maxLength={MAX_MESSAGE_LENGTH}
                onChange={(e) => {
                  setDraft(e.target.value);
                  if (sendFeedback) setSendFeedback(null);
                }}
                onKeyDown={(e) => {
                  if (e.key === 'Enter' && !e.shiftKey) {
                    e.preventDefault();
                    void handleSubmit(e);
                  }
                }}
                placeholder="Write a message…"
                aria-describedby="fan-chat-help"
                className="min-h-[42px] max-h-28 min-w-0 flex-1 resize-none rounded-xl border border-slate-700 bg-slate-950 px-3 py-2.5 text-base text-white placeholder-slate-500 transition focus:border-emerald-500 sm:px-3.5 sm:text-sm"
              />
              <button
                type="submit"
                disabled={trimmedLen === 0}
                aria-busy={inFlightCount > 0}
                className="inline-flex h-[42px] shrink-0 items-center justify-center rounded-xl bg-emerald-500 px-4 text-sm font-bold text-slate-950 transition hover:bg-emerald-400 disabled:cursor-not-allowed disabled:opacity-50"
              >
                Send
              </button>
            </div>
            <div className="flex items-center justify-between gap-2 text-[11px] text-slate-500">
              <span id="fan-chat-help">Max 5 messages / 10s · AI moderated</span>
              <span className="shrink-0 tabular-nums">
                {draft.length}/{MAX_MESSAGE_LENGTH}
              </span>
            </div>
          </form>
        ) : (
          <div className="mt-3 flex flex-wrap items-center justify-between gap-2 rounded-xl border border-slate-800 bg-slate-950/70 px-3.5 py-2.5">
            <p className="text-xs text-slate-300">Join the live conversation with fellow fans.</p>
            <button
              type="button"
              onClick={onRequestSignIn}
              className="rounded-lg bg-emerald-500/15 px-3 py-1.5 text-xs font-semibold text-emerald-300 ring-1 ring-emerald-500/40 transition hover:bg-emerald-500/25"
            >
              Sign in to chat
            </button>
          </div>
        )}
      </div>
    </section>
  );
}
