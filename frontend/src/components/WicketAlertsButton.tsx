import { useEffect, useState } from 'react';
import {
  fetchPushPublicKey,
  subscribeToWicketPush,
  unsubscribeFromWicketPush,
} from '../api/client';
import { ApiError } from '../types/auth';
import {
  ensureServiceWorkerRegistration,
  isWebPushSupported,
  serializePushSubscription,
  urlBase64ToUint8Array,
} from '../utils/webPush';

type PushState =
  | 'checking'
  | 'unsupported'
  | 'unavailable'
  | 'denied'
  | 'unsubscribed'
  | 'subscribed';

interface WicketAlertsButtonProps {
  matchId: string;
  disabled?: boolean;
}

export function WicketAlertsButton({ matchId, disabled = false }: WicketAlertsButtonProps) {
  const [state, setState] = useState<PushState>(() => {
    if (!isWebPushSupported()) return 'unsupported';
    if (Notification.permission === 'denied') return 'denied';
    return 'checking';
  });
  const [publicKey, setPublicKey] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [feedback, setFeedback] = useState<{ kind: 'info' | 'error'; text: string } | null>(null);

  useEffect(() => {
    if (!isWebPushSupported()) {
      setState('unsupported');
      return;
    }

    let cancelled = false;

    async function inspectStatus() {
      if (Notification.permission === 'denied') {
        if (!cancelled) setState('denied');
        return;
      }

      try {
        const keyRes = await fetchPushPublicKey();
        if (cancelled) return;
        if (!keyRes.enabled || !keyRes.publicKey) {
          setPublicKey(null);
          setState('unavailable');
          return;
        }
        setPublicKey(keyRes.publicKey);

        const reg = await navigator.serviceWorker.getRegistration('/');
        const existing = reg ? await reg.pushManager.getSubscription() : null;
        if (!cancelled) {
          setState(existing ? 'subscribed' : 'unsubscribed');
        }
      } catch {
        if (!cancelled) {
          // Non-fatal: keep button disabled as unavailable when offline/unreachable.
          setState('unavailable');
        }
      }
    }

    void inspectStatus();
    return () => {
      cancelled = true;
    };
  }, [matchId]);

  async function handleEnable() {
    if (!isWebPushSupported()) {
      setState('unsupported');
      return;
    }
    if (!publicKey) {
      setState('unavailable');
      return;
    }

    setBusy(true);
    setFeedback(null);

    let createdSubscription: PushSubscription | null = null;
    try {
      const permission =
        Notification.permission === 'granted'
          ? 'granted'
          : await Notification.requestPermission();

      if (permission === 'denied') {
        setState('denied');
        setFeedback({
          kind: 'info',
          text: 'Notifications are blocked. Enable them in your browser site settings to receive wicket alerts.',
        });
        return;
      }
      if (permission !== 'granted') {
        setState('unsubscribed');
        setFeedback({
          kind: 'info',
          text: 'Permission dismissed. Tap again anytime to turn on wicket alerts.',
        });
        return;
      }

      const registration = await ensureServiceWorkerRegistration();
      const existing = await registration.pushManager.getSubscription();
      const subscription =
        existing ??
        (await registration.pushManager.subscribe({
          userVisibleOnly: true,
          applicationServerKey: urlBase64ToUint8Array(publicKey),
        }));
      if (!existing) {
        createdSubscription = subscription;
      }

      const serialized = serializePushSubscription(subscription);
      await subscribeToWicketPush(matchId, serialized);
      setState('subscribed');
      setFeedback({
        kind: 'info',
        text: 'Wicket alerts enabled (max 1 per minute).',
      });
    } catch (err) {
      // Keep browser and server state in sync if the API call failed.
      if (createdSubscription) {
        await createdSubscription.unsubscribe().catch(() => undefined);
      }
      const message =
        err instanceof ApiError
          ? err.message
          : err instanceof Error
            ? err.message
            : 'Could not enable wicket alerts.';
      setFeedback({ kind: 'error', text: message });
      if (Notification.permission === 'denied') {
        setState('denied');
      }
    } finally {
      setBusy(false);
    }
  }

  async function handleDisable() {
    setBusy(true);
    setFeedback(null);

    try {
      const reg = await navigator.serviceWorker.getRegistration('/');
      const subscription = reg ? await reg.pushManager.getSubscription() : null;
      if (subscription) {
        await unsubscribeFromWicketPush(matchId, subscription.endpoint).catch(() => undefined);
        await subscription.unsubscribe();
      }
      setState('unsubscribed');
      setFeedback({ kind: 'info', text: 'Wicket alerts turned off for this device.' });
    } catch (err) {
      const message =
        err instanceof Error ? err.message : 'Could not unsubscribe from wicket alerts.';
      setFeedback({ kind: 'error', text: message });
    } finally {
      setBusy(false);
    }
  }

  const bellIcon = (
    <svg
      xmlns="http://www.w3.org/2000/svg"
      viewBox="0 0 24 24"
      fill="none"
      stroke="currentColor"
      strokeWidth="2"
      strokeLinecap="round"
      strokeLinejoin="round"
      className="h-3.5 w-3.5 shrink-0"
      aria-hidden="true"
    >
      <path d="M6 8a6 6 0 0 1 12 0c0 7 3 9 3 9H3s3-2 3-9" />
      <path d="M10.3 21a1.94 1.94 0 0 0 3.4 0" />
    </svg>
  );

  const bellOffIcon = (
    <svg
      xmlns="http://www.w3.org/2000/svg"
      viewBox="0 0 24 24"
      fill="none"
      stroke="currentColor"
      strokeWidth="2"
      strokeLinecap="round"
      strokeLinejoin="round"
      className="h-3.5 w-3.5 shrink-0"
      aria-hidden="true"
    >
      <path d="M8.7 3A6 6 0 0 1 18 8a21.3 21.3 0 0 0 .6 5" />
      <path d="M17 17H3s3-2 3-9a4.67 4.67 0 0 1 .3-1.7" />
      <path d="M10.3 21a1.94 1.94 0 0 0 3.4 0" />
      <path d="m2 2 20 20" />
    </svg>
  );

  if (state === 'unsupported') {
    return (
      <div className="flex flex-wrap items-center justify-between gap-2 border-t border-slate-800/80 pt-3">
        <span className="inline-flex items-center gap-1.5 text-[11px] text-slate-400">
          {bellOffIcon}
          Wicket alerts aren’t supported in this browser.
        </span>
      </div>
    );
  }

  if (state === 'denied') {
    return (
      <div className="flex flex-wrap items-center justify-between gap-2 border-t border-slate-800/80 pt-3">
        <span
          role="status"
          className="inline-flex items-center gap-1.5 text-[11px] text-amber-300"
        >
          {bellOffIcon}
          Wicket alerts blocked — allow notifications in browser settings to opt in.
        </span>
      </div>
    );
  }

  if (state === 'unavailable') {
    return (
      <div className="flex flex-wrap items-center justify-between gap-2 border-t border-slate-800/80 pt-3">
        <span className="inline-flex items-center gap-1.5 text-[11px] text-slate-500">
          {bellOffIcon}
          Wicket push alerts are currently unavailable.
        </span>
      </div>
    );
  }

  const isSubscribed = state === 'subscribed';
  const isChecking = state === 'checking';

  return (
    <div className="space-y-1.5 border-t border-slate-800/80 pt-3">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <span className="text-xs text-slate-400">
          {isSubscribed
            ? 'Wicket push alerts are on for this device.'
            : 'Get a browser alert when a wicket falls.'}
        </span>
        <button
          type="button"
          disabled={disabled || busy || isChecking}
          aria-pressed={isSubscribed}
          aria-label={
            isSubscribed
              ? 'Unsubscribe from wicket alerts'
              : 'Enable wicket push notifications'
          }
          onClick={() => void (isSubscribed ? handleDisable() : handleEnable())}
          className={`inline-flex shrink-0 items-center gap-1.5 rounded-lg px-2.5 py-1.5 text-xs font-semibold transition disabled:opacity-50 ${
            isSubscribed
              ? 'border border-emerald-500/40 bg-emerald-500/15 text-emerald-200 hover:bg-emerald-500/25'
              : 'border border-slate-700 bg-slate-950 text-slate-200 hover:border-emerald-500/50 hover:text-emerald-200'
          }`}
        >
          {isSubscribed ? bellIcon : bellOffIcon}
          {busy
            ? isSubscribed
              ? 'Turning off…'
              : 'Enabling…'
            : isChecking
              ? 'Checking…'
              : isSubscribed
                ? 'Unsubscribe'
                : 'Wicket alerts'}
        </button>
      </div>
      {feedback && (
        <p
          role={feedback.kind === 'error' ? 'alert' : 'status'}
          aria-live="polite"
          className={`text-[11px] ${
            feedback.kind === 'error' ? 'text-rose-300' : 'text-emerald-300'
          }`}
        >
          {feedback.text}
        </p>
      )}
    </div>
  );
}
