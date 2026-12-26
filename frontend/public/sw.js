/* Krikbuzz Live service worker.
 *
 * Build step replaces __SW_VERSION__ with a hash of the built bundle so every
 * new deploy installs a fresh cache and removes all previous krikbuzz-* caches.
 *
 * Security / privacy rules:
 * - Only GET same-origin requests without Authorization are ever considered.
 * - NEVER cache login/auth, chat, predictions, leaderboard, ask, admin simulate,
 *   health, summaries, or WebSocket requests.
 * - Cache only the app shell, static assets, and public scorecard/balls endpoints
 *   (/api/matches and /api/matches/{id}/balls).
 */

const SW_VERSION = '__SW_VERSION__';
const CACHE_PREFIX = 'krikbuzz-';
const STATIC_CACHE = `${CACHE_PREFIX}static-${SW_VERSION}`;
const DATA_CACHE = `${CACHE_PREFIX}data-${SW_VERSION}`;

const APP_SHELL_ASSETS = [
  '/',
  '/index.html',
  '/manifest.webmanifest',
  '/favicon.svg',
  '/icons/icon-192.png',
  '/icons/icon-512.png',
  '/icons/icon-maskable-512.png',
  '/icons/apple-touch-icon.png',
];

// Explicit allowlist of public API endpoints whose last response may open offline.
const PUBLIC_SCOREBOARD_PATH = /^\/api\/matches$/;
const PUBLIC_BALLS_PATH = /^\/api\/matches\/[^/]+\/balls$/;

// Explicit denylist (defense in depth — never cache even if paths evolve).
const NEVER_CACHE_PATH =
  /^\/(ws|api\/auth|api\/health|api\/push|api\/matches\/[^/]+\/(chat|predictions|leaderboard|ask|simulate|summaries|push-subscriptions))(\/|$)/;

function isCacheableStaticPath(pathname) {
  return (
    pathname.startsWith('/assets/') ||
    pathname.startsWith('/icons/') ||
    pathname === '/favicon.svg' ||
    pathname === '/manifest.webmanifest'
  );
}

function isCacheablePublicMatchDataPath(pathname) {
  return PUBLIC_SCOREBOARD_PATH.test(pathname) || PUBLIC_BALLS_PATH.test(pathname);
}

function canCacheResponse(response) {
  if (!response || !response.ok || response.status !== 200) return false;
  if (response.type !== 'basic' && response.type !== 'default') return false;
  if (response.headers.has('set-cookie')) return false;
  const cacheControl = (response.headers.get('cache-control') || '').toLowerCase();
  if (cacheControl.includes('no-store')) return false;
  return true;
}

async function markOfflineResponse(cachedResponse) {
  const headers = new Headers(cachedResponse.headers);
  headers.set('X-Krikbuzz-Offline-Cache', 'true');
  const body = await cachedResponse.arrayBuffer();
  return new Response(body, {
    status: cachedResponse.status,
    statusText: cachedResponse.statusText,
    headers,
  });
}

self.addEventListener('install', (event) => {
  event.waitUntil(
    caches
      .open(STATIC_CACHE)
      .then((cache) =>
        // Add shell assets resiliently so one optional file cannot block SW install.
        Promise.all(
          APP_SHELL_ASSETS.map((url) =>
            cache.add(new Request(url, { cache: 'reload' })).catch(() => undefined),
          ),
        ),
      )
      .then(() => self.skipWaiting()),
  );
});

self.addEventListener('activate', (event) => {
  event.waitUntil(
    caches
      .keys()
      .then((keys) =>
        Promise.all(
          keys
            .filter(
              (key) =>
                key.startsWith(CACHE_PREFIX) && key !== STATIC_CACHE && key !== DATA_CACHE,
            )
            .map((key) => caches.delete(key)),
        ),
      )
      .then(() => self.clients.claim()),
  );
});

self.addEventListener('fetch', (event) => {
  const { request } = event;

  // Never touch non-GET requests or authenticated requests.
  if (request.method !== 'GET') return;
  if (request.headers.has('authorization')) return;

  const url = new URL(request.url);
  if (url.origin !== self.location.origin) return;

  // Never intercept the service worker script itself.
  if (url.pathname === '/sw.js') return;

  // Defense in depth: never cache auth, chat, predictions, leaderboard, ask, ws, etc.
  if (NEVER_CACHE_PATH.test(url.pathname)) return;

  // 1) App navigations: network-first, fall back to cached index.html when offline.
  if (request.mode === 'navigate') {
    event.respondWith(
      fetch(request.url, { cache: 'no-store', credentials: 'same-origin' })
        .then((response) => {
          if (canCacheResponse(response)) {
            const copy = response.clone();
            void caches.open(STATIC_CACHE).then((cache) => cache.put('/index.html', copy));
          }
          return response;
        })
        .catch(async () => {
          const cache = await caches.open(STATIC_CACHE);
          const fallback =
            (await cache.match('/index.html', { ignoreSearch: true })) ||
            (await cache.match('/', { ignoreSearch: true }));
          if (fallback) return fallback;
          return new Response('Offline', {
            status: 503,
            headers: { 'Content-Type': 'text/plain; charset=utf-8' },
          });
        }),
    );
    return;
  }

  // 2) Hashed build assets & icons/manifest.
  if (isCacheableStaticPath(url.pathname)) {
    const isHashedAsset = url.pathname.startsWith('/assets/');
    event.respondWith(
      caches.open(STATIC_CACHE).then(async (cache) => {
        if (isHashedAsset) {
          const cached = await cache.match(request);
          if (cached) return cached;
          const response = await fetch(request);
          if (canCacheResponse(response)) {
            void cache.put(request, response.clone());
          }
          return response;
        }

        // Network-first for manifest & icons so updates appear immediately on deploy.
        try {
          const response = await fetch(request);
          if (canCacheResponse(response)) {
            void cache.put(request, response.clone());
          }
          return response;
        } catch {
          const cached = await cache.match(request);
          if (cached) return cached;
          throw new Error('Offline and asset not cached');
        }
      }),
    );
    return;
  }

  // 3) Public scoreboard & recent balls: network-first, cache last 200 response for offline open.
  if (isCacheablePublicMatchDataPath(url.pathname)) {
    event.respondWith(
      fetch(request)
        .then((response) => {
          if (canCacheResponse(response)) {
            const copy = response.clone();
            void caches.open(DATA_CACHE).then((cache) => cache.put(request, copy));
          }
          return response;
        })
        .catch(async () => {
          const cache = await caches.open(DATA_CACHE);
          const cached = await cache.match(request);
          if (cached) {
            return markOfflineResponse(cached);
          }
          throw new Error('Offline and no cached match data');
        }),
    );
  }
});

self.addEventListener('push', (event) => {
  let payload = {
    title: 'WICKET!',
    body: 'Tap to see the live scoreboard.',
    matchId: 'demo',
    url: '/',
  };

  if (event.data) {
    try {
      const parsed = event.data.json();
      if (parsed && typeof parsed === 'object') {
        payload = {
          title: typeof parsed.title === 'string' && parsed.title ? parsed.title : payload.title,
          body: typeof parsed.body === 'string' && parsed.body ? parsed.body : payload.body,
          matchId: typeof parsed.matchId === 'string' && parsed.matchId ? parsed.matchId : payload.matchId,
          url: typeof parsed.url === 'string' && parsed.url.startsWith('/') ? parsed.url : '/',
        };
      }
    } catch {
      try {
        const text = event.data.text();
        if (text) payload.body = text;
      } catch {
        // Keep safe defaults.
      }
    }
  }

  event.waitUntil(
    self.registration.showNotification(payload.title, {
      body: payload.body,
      icon: '/icons/icon-192.png',
      badge: '/icons/icon-192.png',
      tag: `krikbuzz-wicket-${payload.matchId}`,
      renotify: true,
      data: { url: payload.url },
    }),
  );
});

self.addEventListener('notificationclick', (event) => {
  event.notification.close();
  const targetUrl =
    event.notification.data &&
    typeof event.notification.data.url === 'string' &&
    event.notification.data.url.startsWith('/')
      ? event.notification.data.url
      : '/';

  event.waitUntil(
    self.clients.matchAll({ type: 'window', includeUncontrolled: true }).then((windowClients) => {
      for (const client of windowClients) {
        if ('focus' in client) {
          try {
            const clientUrl = new URL(client.url);
            if (clientUrl.origin === self.location.origin) {
              return client.focus();
            }
          } catch {
            // Ignore malformed client URLs.
          }
        }
      }
      if (self.clients.openWindow) {
        return self.clients.openWindow(targetUrl);
      }
      return undefined;
    }),
  );
});
