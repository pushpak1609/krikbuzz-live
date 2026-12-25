import { type FormEvent, useState } from 'react';
import { askMatchQuestion } from '../api/client';
import { ApiError, type AuthResponse } from '../types/auth';

interface AskMatchPanelProps {
  matchId: string;
  auth: AuthResponse | null;
  onRequestSignIn: () => void;
}

interface QaItem {
  id: number;
  question: string;
  answer: string;
}

const MAX_QUESTION_LENGTH = 250;
const QUICK_QUESTIONS = [
  'What is the score?',
  'Who is the top scorer?',
  'Who has the most wickets?',
  'Most sixes?',
  'Extras breakdown?',
];

export function AskMatchPanel({ matchId, auth, onRequestSignIn }: AskMatchPanelProps) {
  const [question, setQuestion] = useState('');
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [history, setHistory] = useState<QaItem[]>([]);

  async function submitQuestion(text: string) {
    const trimmed = text.trim();
    if (!trimmed) return;
    if (!auth) {
      onRequestSignIn();
      return;
    }

    setLoading(true);
    setError(null);
    try {
      const res = await askMatchQuestion(matchId, auth.token, trimmed);
      setHistory((prev) => [
        { id: Date.now(), question: trimmed, answer: res.answer },
        ...prev.slice(0, 9),
      ]);
      setQuestion('');
    } catch (err) {
      if (err instanceof ApiError) {
        if (err.status === 401) {
          setError('Please sign in to ask match questions.');
        } else if (err.status === 429) {
          setError(err.message || 'Rate limit reached. Please wait a moment before asking again.');
        } else {
          setError(err.message);
        }
      } else {
        setError('Could not reach the server. Please try again.');
      }
    } finally {
      setLoading(false);
    }
  }

  function handleSubmit(e: FormEvent) {
    e.preventDefault();
    void submitQuestion(question);
  }

  return (
    <section
      aria-label="Ask match stats assistant"
      className="rounded-2xl border border-slate-800 bg-slate-900/95 p-4 shadow-xl sm:p-6"
    >
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div className="flex items-center gap-2">
          <h2 className="text-base font-bold text-white sm:text-lg">Ask Match AI</h2>
          <span className="rounded-full bg-sky-500/15 px-2 py-0.5 text-[10px] font-semibold text-sky-300 ring-1 ring-sky-500/30">
            DB grounded
          </span>
        </div>
        <span className="text-[11px] text-slate-400">Stats checked against DB</span>
      </div>

      {/* Quick question chips */}
      <div className="mt-3 flex flex-wrap gap-1.5">
        {QUICK_QUESTIONS.map((chip) => (
          <button
            key={chip}
            type="button"
            disabled={loading}
            onClick={() => {
              setQuestion(chip);
              if (auth) {
                void submitQuestion(chip);
              }
            }}
            className="rounded-full border border-slate-700/80 bg-slate-950/70 px-2.5 py-1 text-[11px] font-medium text-slate-200 transition hover:border-sky-500/50 hover:text-sky-200 disabled:opacity-50"
          >
            {chip}
          </button>
        ))}
      </div>

      {!auth ? (
        <div className="mt-3 flex flex-wrap items-center justify-between gap-2 rounded-xl border border-slate-800 bg-slate-950/60 px-3.5 py-3">
          <p className="text-xs text-slate-300">
            Sign in to ask live questions about scores, batters, bowlers, and chase stats.
          </p>
          <button
            type="button"
            onClick={onRequestSignIn}
            className="shrink-0 rounded-lg bg-emerald-500 px-3 py-1.5 text-xs font-semibold text-slate-950 transition hover:bg-emerald-400"
          >
            Sign in to ask
          </button>
        </div>
      ) : (
        <form onSubmit={handleSubmit} className="mt-3 space-y-2">
          <label htmlFor="ask-match-input" className="sr-only">
            Ask a question about this match
          </label>
          <div className="flex gap-2">
            <input
              id="ask-match-input"
              type="text"
              value={question}
              onChange={(e) => setQuestion(e.target.value.slice(0, MAX_QUESTION_LENGTH))}
              placeholder="Ask e.g. Who scored the most runs?"
              disabled={loading}
              aria-describedby="ask-match-help"
              className="min-w-0 flex-1 rounded-xl border border-slate-700 bg-slate-950 px-3 py-2 text-base text-white placeholder-slate-500 focus:border-sky-500 disabled:opacity-60 sm:text-sm"
            />
            <button
              type="submit"
              disabled={loading || !question.trim()}
              className="shrink-0 rounded-xl bg-sky-500 px-4 py-2 text-xs font-bold text-slate-950 transition hover:bg-sky-400 disabled:opacity-50 sm:text-sm"
            >
              {loading ? 'Asking…' : 'Ask'}
            </button>
          </div>
          <div className="flex items-center justify-between gap-2 text-[11px] text-slate-500">
            <span id="ask-match-help">Only answers verified by match DB numbers</span>
            <span className="shrink-0 tabular-nums">
              {question.length}/{MAX_QUESTION_LENGTH}
            </span>
          </div>
        </form>
      )}

      {error && (
        <div
          role="alert"
          className="mt-3 flex flex-wrap items-center justify-between gap-2 rounded-xl border border-rose-500/40 bg-rose-950/35 px-3 py-2 text-xs text-rose-200"
        >
          <span>{error}</span>
          {auth && question.trim() && (
            <button
              type="button"
              onClick={() => void submitQuestion(question)}
              className="rounded-md bg-rose-500/20 px-2.5 py-1 text-[11px] font-semibold text-rose-100 ring-1 ring-rose-400/40 hover:bg-rose-500/30"
            >
              Retry
            </button>
          )}
        </div>
      )}

      {loading && (
        <div
          aria-busy="true"
          className="mt-3 animate-pulse rounded-xl border border-sky-500/20 bg-sky-950/20 px-3.5 py-3"
        >
          <p className="text-xs font-medium text-sky-300">Checking match database stats…</p>
          <div className="mt-2 h-3 w-3/4 rounded bg-slate-800" />
        </div>
      )}

      {history.length === 0 && !loading ? (
        <div className="mt-3 rounded-xl border border-dashed border-slate-700 bg-slate-950/40 px-3.5 py-5 text-center">
          <p className="text-xs font-medium text-slate-300">No questions asked yet</p>
          <p className="mt-1 text-[11px] text-slate-500">
            Tap a quick question above or type your own to get verified match stats.
          </p>
        </div>
      ) : (
        history.length > 0 && (
          <ul aria-live="polite" aria-label="Match answers" className="mt-3 space-y-2.5">
            {history.map((item) => (
              <li
                key={item.id}
                className="rounded-xl border border-slate-800 bg-slate-950/70 p-3"
              >
                <p className="break-words text-xs font-semibold text-sky-300">Q: {item.question}</p>
                <p className="mt-1 break-words text-sm leading-snug text-slate-100">{item.answer}</p>
              </li>
            ))}
          </ul>
        )
      )}
    </section>
  );
}
