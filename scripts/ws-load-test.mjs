#!/usr/bin/env node
/**
 * WebSocket load test for Krikbuzz Live.
 * Connects N concurrent clients to /ws?matchId=<id>&since=<seq>,
 * collects delivered balls for a fixed duration, and reports:
 *   - connected / failed clients
 *   - missed balls, duplicate balls, out-of-order deliveries
 *   - delivery delay (createdAt -> client receive timestamp)
 *   - fan-out spread across all clients for the same seq
 *
 * Usage:
 *   node scripts/ws-load-test.mjs [--clients=50] [--duration-ms=15000] [--host=localhost:8080] [--matchId=demo] [--reconnect-sample=5]
 *   node scripts/ws-load-test.mjs --host=localhost:8081,localhost:8082 --clients=50 --reconnect-sample=10
 */

function parseHostEntry(raw) {
  let protocol = 'ws';
  let httpProtocol = 'http';
  let host = raw.trim();
  const schemeMatch = host.match(/^(wss|ws|https|http):\/\/(.+)$/i);
  if (schemeMatch) {
    const scheme = schemeMatch[1].toLowerCase();
    host = schemeMatch[2].replace(/\/+$/, '');
    if (scheme === 'wss' || scheme === 'https') {
      protocol = 'wss';
      httpProtocol = 'https';
    }
  } else {
    host = host.replace(/\/+$/, '');
  }
  return { host, protocol, httpProtocol };
}

function parseArgs(argv) {
  const args = {
    clients: 50,
    durationMs: 15000,
    host: 'localhost:8080',
    hosts: [],
    matchId: 'demo',
    protocol: 'ws',
    httpProtocol: 'http',
    since: null,
    reconnectSample: 0,
    clockSync: true,
    clockOffsetOverride: null,
  };

  for (const raw of argv) {
    if (!raw.startsWith('--')) continue;
    const eq = raw.indexOf('=');
    const key = eq === -1 ? raw.slice(2) : raw.slice(2, eq);
    const val = eq === -1 ? 'true' : raw.slice(eq + 1);
    if (key === 'clients') args.clients = Number(val);
    else if (key === 'duration-ms') args.durationMs = Number(val);
    else if (key === 'host' || key === 'hosts') args.host = val;
    else if (key === 'matchId') args.matchId = val;
    else if (key === 'since') args.since = Number(val);
    else if (key === 'reconnect-sample') args.reconnectSample = Number(val);
    else if (key === 'no-clock-sync') args.clockSync = false;
    else if (key === 'clock-offset-ms') args.clockOffsetOverride = Number(val);
    else if (key === 'tls' && val === 'true') {
      args.protocol = 'wss';
      args.httpProtocol = 'https';
    }
  }

  const rawHosts = args.host.split(',').map((h) => h.trim()).filter(Boolean);
  args.hosts = rawHosts.map((h) => {
    const parsed = parseHostEntry(h);
    if (args.protocol === 'wss' && parsed.protocol === 'ws' && !/^(ws|http):\/\//i.test(h)) {
      return { host: parsed.host, protocol: 'wss', httpProtocol: 'https' };
    }
    return parsed;
  });
  args.host = args.hosts[0].host;
  args.protocol = args.hosts[0].protocol;
  args.httpProtocol = args.hosts[0].httpProtocol;

  return args;
}

function isLocalHost(host) {
  return /^(localhost|127\.0\.0\.1|\[\:\:1\])(:\d+)?$/i.test(host);
}

/**
 * Estimates (localClockMs - serverClockMs) by observing HTTP Date header second transitions.
 * HTTP Date headers have 1s resolution truncated downward, so bracketing the exact moment
 * the header flips to second S gives sub-150ms accuracy without requiring server changes.
 */
async function measureClockOffset(args) {
  if (args.clockOffsetOverride !== null && !Number.isNaN(args.clockOffsetOverride)) {
    return { offsetMs: args.clockOffsetOverride, uncertaintyMs: 0, samples: 0, source: 'override' };
  }
  if (!args.clockSync || isLocalHost(args.host)) {
    return { offsetMs: 0, uncertaintyMs: 0, samples: 0, source: 'skipped' };
  }

  const url = `${args.httpProtocol}://${args.host}/api/health`;
  // Warm up connection so TLS handshake does not inflate the first flip bracket.
  await fetch(url, { cache: 'no-store' }).then((r) => r.text()).catch(() => {});

  let prevDate = null;
  let prevT1 = null;
  const estimates = [];

  for (let i = 0; i < 80 && estimates.length < 3; i++) {
    const t0 = Date.now();
    const res = await fetch(url, { cache: 'no-store' });
    const t1 = Date.now();
    await res.text();
    const dateHeader = res.headers.get('date');
    const rtt = t1 - t0;
    if (!dateHeader) break;

    if (prevDate && dateHeader !== prevDate && prevT1 !== null && rtt < 300) {
      const serverFlipMs = Date.parse(dateHeader);
      if (!Number.isNaN(serverFlipMs)) {
        const localFlipMs = (prevT1 + t0) / 2;
        const uncertaintyMs = Math.max(t1 - prevT1, 0) / 2;
        estimates.push({ offsetMs: localFlipMs - serverFlipMs, uncertaintyMs });
      }
    }
    prevDate = dateHeader;
    prevT1 = t1;
    await new Promise((r) => setTimeout(r, 60));
  }

  if (estimates.length === 0) {
    return { offsetMs: 0, uncertaintyMs: null, samples: 0, source: 'unavailable' };
  }
  estimates.sort((a, b) => a.offsetMs - b.offsetMs);
  const median = estimates[Math.floor(estimates.length / 2)];
  return {
    offsetMs: Math.round(median.offsetMs),
    uncertaintyMs: Math.round(median.uncertaintyMs),
    samples: estimates.length,
    source: 'http-date-flip',
  };
}

function percentile(sorted, p) {
  if (sorted.length === 0) return 0;
  const idx = Math.min(sorted.length - 1, Math.max(0, Math.ceil((p / 100) * sorted.length) - 1));
  return sorted[idx];
}

function formatStats(values) {
  if (values.length === 0) return 'n/a';
  const sorted = [...values].sort((a, b) => a - b);
  const sum = sorted.reduce((acc, v) => acc + v, 0);
  const avg = sum / sorted.length;
  return (
    `min=${sorted[0].toFixed(1)}ms avg=${avg.toFixed(1)}ms ` +
    `p50=${percentile(sorted, 50).toFixed(1)}ms ` +
    `p95=${percentile(sorted, 95).toFixed(1)}ms ` +
    `p99=${percentile(sorted, 99).toFixed(1)}ms ` +
    `max=${sorted[sorted.length - 1].toFixed(1)}ms`
  );
}

async function fetchCurrentLastSeq(args) {
  const url = `${args.httpProtocol}://${args.host}/api/matches`;
  const res = await fetch(url);
  if (!res.ok) {
    throw new Error(`Failed to fetch ${url}: HTTP ${res.status}`);
  }
  const data = await res.json();
  const match = (data.matches || []).find((m) => m.id === args.matchId);
  if (!match) {
    throw new Error(`Match '${args.matchId}' not found on ${url}`);
  }
  return match.lastSeq ?? 0;
}

function connectClient(id, url, state, shouldClose) {
  return new Promise((resolve) => {
    const ws = new WebSocket(url);
    state.socket = ws;

    const timeout = setTimeout(() => {
      if (!state.connected) {
        state.connectError = 'connect timeout (5s)';
        try {
          ws.close();
        } catch {
          // ignore
        }
        resolve(false);
      }
    }, 5000);

    ws.onopen = () => {
      clearTimeout(timeout);
      state.connected = true;
      resolve(true);
    };

    ws.onmessage = (event) => {
      const receivedAt = Date.now();
      let msg;
      try {
        msg = JSON.parse(String(event.data));
      } catch {
        state.parseErrors++;
        return;
      }
      if (msg?.type === 'commentary' || msg?.type === 'innings_summary') {
        state.liveUpdates++;
        return;
      }
      if (msg?.type !== 'ball' || !Number.isInteger(msg.seq)) {
        state.unexpectedMessages++;
        return;
      }

      const seq = msg.seq;
      if (state.seen.has(seq)) {
        state.duplicates++;
      } else {
        state.seen.add(seq);
      }

      if (state.lastSeq !== null && seq <= state.lastSeq) {
        state.outOfOrder++;
      }
      state.lastSeq = seq;
      state.messages++;

      const createdAtMs = msg.createdAt ? Date.parse(msg.createdAt) : NaN;
      if (!Number.isNaN(createdAtMs)) {
        const delay = receivedAt - createdAtMs;
        state.delaysMs.push(delay);
        state.delaysBySeq.set(seq, delay);
      }
      state.arrivalsBySeq.set(seq, receivedAt);
    };

    ws.onerror = () => {
      if (!state.connected) {
        clearTimeout(timeout);
        state.connectError = 'websocket error';
        resolve(false);
      } else if (!shouldClose()) {
        state.runtimeErrors++;
      }
    };

    ws.onclose = () => {
      clearTimeout(timeout);
      if (!state.connected) {
        resolve(false);
      }
    };
  });
}

async function main() {
  if (typeof WebSocket !== 'function') {
    console.error('This script requires Node.js with built-in WebSocket (Node 22+/24).');
    process.exit(1);
  }

  const args = parseArgs(process.argv.slice(2));
  const clockSync = await measureClockOffset(args);
  const startSince = args.since !== null ? args.since : await fetchCurrentLastSeq(args);
  const wsUrl = (target, since) =>
    `${target.protocol}://${target.host}/ws?matchId=${encodeURIComponent(args.matchId)}&since=${encodeURIComponent(String(since))}`;

  console.log(`Krikbuzz Live WebSocket load test`);
  if (args.hosts.length === 1) {
    console.log(`  Target:           ${wsUrl(args.hosts[0], startSince)}`);
  } else {
    console.log(`  Targets:          ${args.hosts.map((h) => wsUrl(h, startSince)).join(' , ')}`);
  }
  console.log(`  Clients:          ${args.clients}`);
  console.log(`  Duration:         ${args.durationMs}ms`);
  console.log(`  Start since seq:  ${startSince}`);
  if (clockSync.source === 'http-date-flip') {
    console.log(
      `  Clock offset:     ${clockSync.offsetMs}ms (±${clockSync.uncertaintyMs}ms, ${clockSync.samples} flips, local - server)`,
    );
  } else if (clockSync.source === 'override') {
    console.log(`  Clock offset:     ${clockSync.offsetMs}ms (manual override, local - server)`);
  } else {
    console.log(`  Clock offset:     0ms (${clockSync.source})`);
  }
  if (args.reconnectSample > 0) {
    console.log(`  Reconnect sample: ${args.reconnectSample} clients will drop & reconnect mid-run`);
  }

  let closing = false;
  const states = Array.from({ length: args.clients }, (_, i) => {
    const target = args.hosts[i % args.hosts.length];
    return {
      id: i,
      target,
      socket: null,
      connected: false,
      connectError: null,
      runtimeErrors: 0,
      parseErrors: 0,
      unexpectedMessages: 0,
      liveUpdates: 0,
      seen: new Set(),
      lastSeq: null,
      messages: 0,
      duplicates: 0,
      outOfOrder: 0,
      delaysMs: [],
      delaysBySeq: new Map(),
      arrivalsBySeq: new Map(),
      reconnects: 0,
    };
  });

  const connectResults = await Promise.all(
    states.map((state) => connectClient(state.id, wsUrl(state.target, startSince), state, () => closing)),
  );
  const connectedCount = connectResults.filter(Boolean).length;
  const failedCount = args.clients - connectedCount;

  if (args.reconnectSample > 0 && connectedCount > 0) {
    const midDelay = Math.floor(args.durationMs / 2);
    setTimeout(async () => {
      if (closing) return;
      const sample = states.filter((s) => s.connected).slice(0, args.reconnectSample);
      await Promise.all(
        sample.map(async (state) => {
          const resumeSince = state.lastSeq !== null ? state.lastSeq : startSince;
          try {
            state.socket?.close();
          } catch {
            // ignore
          }
          await new Promise((r) => setTimeout(r, 250));
          if (closing) return;
          state.reconnects++;
          await connectClient(state.id, wsUrl(state.target, resumeSince), state, () => closing);
        }),
      );
    }, midDelay);
  }

  await new Promise((r) => setTimeout(r, args.durationMs));
  closing = true;

  for (const state of states) {
    try {
      state.socket?.close();
    } catch {
      // ignore
    }
  }
  await new Promise((r) => setTimeout(r, 250));

  // Build union of all seqs observed across all clients (must be > startSince)
  const allSeqs = new Set();
  for (const state of states) {
    for (const seq of state.seen) {
      if (seq > startSince) allSeqs.add(seq);
    }
  }
  const sortedExpectedSeqs = [...allSeqs].sort((a, b) => a - b);

  // Also check if any sequence numbers are missing inside the observed range itself
  let globalRangeGaps = 0;
  for (let i = 1; i < sortedExpectedSeqs.length; i++) {
    const diff = sortedExpectedSeqs[i] - sortedExpectedSeqs[i - 1];
    if (diff > 1) {
      globalRangeGaps += diff - 1;
    }
  }

  let totalMessages = 0;
  let totalMissed = 0;
  let totalDuplicates = 0;
  let totalOutOfOrder = 0;
  let totalErrors = 0;
  let clientsWithIssues = 0;
  const allDelays = [];
  const spreadsBySeq = [];

  for (const state of states) {
    totalMessages += state.messages;
    totalDuplicates += state.duplicates;
    totalOutOfOrder += state.outOfOrder;
    totalErrors += state.runtimeErrors + state.parseErrors + state.unexpectedMessages;
    allDelays.push(...state.delaysMs);

    let missedForClient = 0;
    for (const seq of sortedExpectedSeqs) {
      if (!state.seen.has(seq)) missedForClient++;
    }
    totalMissed += missedForClient;

    if (
      !state.connected ||
      missedForClient > 0 ||
      state.duplicates > 0 ||
      state.outOfOrder > 0 ||
      state.parseErrors > 0 ||
      state.unexpectedMessages > 0
    ) {
      clientsWithIssues++;
    }
  }

  for (const seq of sortedExpectedSeqs) {
    const times = [];
    for (const state of states) {
      const t = state.arrivalsBySeq.get(seq);
      if (t !== undefined) times.push(t);
    }
    if (times.length >= 2) {
      times.sort((a, b) => a - b);
      spreadsBySeq.push(times[times.length - 1] - times[0]);
    }
  }

  const correctedDelays = allDelays.map((d) => d - clockSync.offsetMs);

  // Also summarize excluding the very first ball after connect burst to distinguish steady state
  const settledDelays = [];
  const settledSpreads = [];
  const firstSeq = sortedExpectedSeqs.length > 0 ? sortedExpectedSeqs[0] : null;
  for (const seq of sortedExpectedSeqs) {
    if (seq === firstSeq) continue;
    const times = [];
    for (const state of states) {
      const t = state.arrivalsBySeq.get(seq);
      if (t !== undefined) times.push(t);
    }
    if (times.length >= 2) {
      times.sort((a, b) => a - b);
      settledSpreads.push(times[times.length - 1] - times[0]);
    }
  }
  for (const state of states) {
    for (const [seq, rawDelay] of state.delaysBySeq) {
      if (seq === firstSeq || seq <= startSince) continue;
      settledDelays.push(rawDelay - clockSync.offsetMs);
    }
  }

  console.log('\n=== Results ===');
  console.log(`  Clients connected:   ${connectedCount}/${args.clients} (failed: ${failedCount})`);
  if (args.hosts.length > 1) {
    for (const h of args.hosts) {
      const hostStates = states.filter((s) => s.target.host === h.host);
      const hostConnected = hostStates.filter((s) => s.connected).length;
      const hostMsgs = hostStates.reduce((acc, s) => acc + s.messages, 0);
      console.log(`    ${h.host}: ${hostConnected}/${hostStates.length} connected, ${hostMsgs} msgs`);
    }
  }
  console.log(`  Unique balls seen:   ${sortedExpectedSeqs.length} (${sortedExpectedSeqs.length > 0 ? `${sortedExpectedSeqs[0]}..${sortedExpectedSeqs[sortedExpectedSeqs.length - 1]}` : 'none'})`);
  console.log(`  Global seq gaps:     ${globalRangeGaps}`);
  console.log(`  Total msgs received: ${totalMessages}`);
  console.log(`  Missed balls:        ${totalMissed}`);
  console.log(`  Duplicate balls:     ${totalDuplicates}`);
  console.log(`  Out-of-order msgs:   ${totalOutOfOrder}`);
  console.log(`  Runtime/parse errs:  ${totalErrors}`);
  console.log(`  Clients with issues: ${clientsWithIssues}`);
  console.log(`  Delay (raw):         ${formatStats(allDelays)}`);
  console.log(`  Delay (clock-corr):  ${formatStats(correctedDelays)}`);
  if (settledDelays.length > 0) {
    console.log(`  Delay (corr,excl1):  ${formatStats(settledDelays)}`);
  }
  console.log(`  Fan-out spread:      ${formatStats(spreadsBySeq)}`);
  if (settledSpreads.length > 0) {
    console.log(`  Spread (excl 1st):   ${formatStats(settledSpreads)}`);
  }

  if (sortedExpectedSeqs.length === 0) {
    console.warn('\nWARNING: No live balls were observed during the test window.');
  }

  const failed =
    failedCount > 0 ||
    globalRangeGaps > 0 ||
    totalMissed > 0 ||
    totalDuplicates > 0 ||
    totalOutOfOrder > 0 ||
    totalErrors > 0 ||
    sortedExpectedSeqs.length === 0;

  process.exit(failed ? 1 : 0);
}

main().catch((err) => {
  console.error('Load test failed:', err.message);
  process.exit(1);
});
