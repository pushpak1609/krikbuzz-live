/**
 * Registers the production service worker and proactively checks for updates
 * when the user returns to the app or regains connectivity so new deploys
 * replace the old cache promptly.
 */
export function registerServiceWorker(): void {
  if (!import.meta.env.PROD) return;
  if (typeof window === 'undefined' || !('serviceWorker' in navigator)) return;

  window.addEventListener('load', () => {
    void navigator.serviceWorker
      .register('/sw.js', { scope: '/', updateViaCache: 'none' })
      .then((registration) => {
        const checkForUpdate = () => {
          void registration.update().catch(() => undefined);
        };

        window.addEventListener('online', checkForUpdate);
        document.addEventListener('visibilitychange', () => {
          if (document.visibilityState === 'visible') {
            checkForUpdate();
          }
        });
      })
      .catch(() => {
        // Non-fatal: app still works fully online without service worker support.
      });
  });
}
