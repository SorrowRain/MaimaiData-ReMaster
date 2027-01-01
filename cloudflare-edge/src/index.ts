interface Env {
  EDGE_BUCKET: R2Bucket;
  PUBLIC_CATALOG?: R2Bucket;
  METRICS?: AnalyticsEngineDataset;
  FEEDBACK_DAILY_LIMIT: string;
  FEEDBACK_IP_LIMIT_PER_HOUR: string;
  FEEDBACK_WEBHOOK_URL?: string;
}

const json = (value: unknown, status: number) => Response.json(value, { status });

function etagMatches(request: Request, etag: string | null): boolean {
  if (!etag) return false;
  const normalized = etag.replace(/^W\//, '');
  return request.headers.get('If-None-Match')?.split(',').some(tag => {
    const trimmed = tag.trim();
    return trimmed === '*' || trimmed.replace(/^W\//, '') === normalized;
  }) ?? false;
}

const catalogManifestCacheControl = 'public, max-age=60';
const catalogTypes: Record<string, string> = {
  json: 'application/json; charset=utf-8',
  png: 'image/png',
  jpg: 'image/jpeg',
  webp: 'image/webp',
  zip: 'application/zip'
};

function catalogError(status: number): Response {
  const headers = new Headers({ 'Cache-Control': 'no-store' });
  if (status === 405) headers.set('Allow', 'GET, HEAD');
  return new Response(null, { status, headers });
}

async function cacheCatalog(key: Request, response: Response): Promise<void> {
  try {
    await caches.default.put(key, response);
  } catch {
    // Cancelling a tee can wait for the client branch, so don't await it here.
    if (response.body && !response.body.locked) void response.body.cancel().catch(() => {});
  }
}

function applyCatalogConditions(request: Request, response: Response, ctx: ExecutionContext): Response {
  const unchanged = etagMatches(request, response.headers.get('ETag'));
  if (request.method === 'GET' && !unchanged) return response;
  if (response.body) ctx.waitUntil(response.body.cancel().catch(() => {}));
  return new Response(null, { status: unchanged ? 304 : 200, headers: response.headers });
}

async function serveCatalog(request: Request, bucket: R2Bucket | undefined, ctx: ExecutionContext, path: string): Promise<Response> {
  const manifest = path === '/v1/catalog' || path === '/v1/catalog/manifest.json';
  const object = path.match(/^\/v1\/catalog\/objects\/[a-f0-9]{64}\.(json|png|jpg|webp|zip)$/);
  if (!bucket || (!manifest && !object)) return catalogError(404);
  const head = request.method === 'HEAD';
  if (!head && request.method !== 'GET') return catalogError(405);

  const key = manifest ? 'v1/catalog/manifest.json' : path.slice(1);
  // Both manifest URLs and HEAD reuse a clean GET, isolated from updates and feedback.
  const cacheKey = new Request(new URL(`/__catalog/${key}`, request.url).toString());
  let cached: Response | undefined;
  try {
    cached = await caches.default.match(cacheKey);
  } catch { /* Cache availability must not block R2 reads. */ }
  if (cached?.status === 200 && cached.body && cached.headers.has('ETag')) {
    // Cache API hits can carry the zone's longer Browser Cache TTL. Restore
    // the pointer's policy on a writable response, preserving Age and ETag.
    if (manifest) {
      cached = new Response(cached.body, cached);
      cached.headers.set('Cache-Control', catalogManifestCacheControl);
    }
    return applyCatalogConditions(request, cached, ctx);
  }
  if (cached?.body) ctx.waitUntil(cached.body.cancel().catch(() => {}));

  try {
    const data = head ? null : await bucket.get(key);
    const metadata = head ? await bucket.head(key) : data;
    if (!metadata) return catalogError(404);
    if (!metadata.httpEtag || !(metadata.size > 0) || (manifest && metadata.size > 256 * 1024) || (!head && !data?.body)) {
      if (data?.body) ctx.waitUntil(data.body.cancel().catch(() => {}));
      return catalogError(502);
    }
    const headers = new Headers({
      ETag: metadata.httpEtag,
      'Content-Type': catalogTypes[object?.[1] ?? 'json'],
      'Content-Length': String(metadata.size),
      'X-Content-Type-Options': 'nosniff',
      'Cache-Control': manifest ? catalogManifestCacheControl : 'public, max-age=31536000, immutable'
    });
    const response = new Response(data?.body ?? null, { headers });
    // A clone can buffer the entire slower branch. Stream large packs straight from R2.
    if (response.body && metadata.size <= 4 * 1024 * 1024) {
      // A cold conditional GET can warm this PoP with the complete 200 even
      // when the requesting device already has a valid local copy.
      const unchanged = etagMatches(request, metadata.httpEtag);
      ctx.waitUntil(cacheCatalog(cacheKey, unchanged ? response : response.clone()));
      return unchanged ? new Response(null, { status: 304, headers }) : response;
    }
    return applyCatalogConditions(request, response, ctx);
  } catch {
    return catalogError(503);
  }
}

async function serveObject(request: Request, env: Env, ctx: ExecutionContext, key: string, apk = false): Promise<Response> {
  if (!apk) {
    const cacheKey = new Request(new URL(`/__obj/${key}`, request.url).toString());
    const cached = await caches.default.match(cacheKey);
    if (cached) {
      if (etagMatches(request, cached.headers.get('ETag'))) {
        return new Response(null, { status: 304, headers: cached.headers });
      }
      return cached;
    }
    const object = await env.EDGE_BUCKET.get(key);
    if (!object) return new Response('Not found', { status: 404 });
    const headers = new Headers({
      ETag: object.httpEtag,
      'Content-Type': 'application/json; charset=utf-8',
      'Cache-Control': 'public, max-age=60'
    });
    const response = new Response(object.body, { headers });
    if (etagMatches(request, object.httpEtag)) {
      ctx.waitUntil(caches.default.put(cacheKey, response));
      return new Response(null, { status: 304, headers });
    }
    ctx.waitUntil(caches.default.put(cacheKey, response.clone()));
    return response;
  }
  const object = await env.EDGE_BUCKET.get(key, { onlyIf: request.headers });
  if (!object) return new Response('Not found', { status: 404 });
  const headers = new Headers({
    ETag: object.httpEtag,
    'Content-Type': 'application/vnd.android.package-archive',
    'Content-Disposition': `attachment; filename="${key.slice('releases/'.length)}"`,
    'Cache-Control': 'public, max-age=300'
  });
  if (!('body' in object) || !object.body) return new Response(null, { status: 304, headers });
  return new Response(object.body, { headers });
}

function recordMetrics(request: Request, env: Env): void {
  const platform = request.headers.get('X-App-Platform');
  if (platform !== 'ios' && platform !== 'android') return;
  const appVersion = (request.headers.get('X-App-Version') ?? '').trim().slice(0, 32);
  const osMajor = (request.headers.get('X-OS-Major') ?? '').trim().slice(0, 16);
  const active = new Set((request.headers.get('X-Active') ?? '').split(',').map(value => value.trim()));
  env.METRICS?.writeDataPoint({ blobs: [platform, appVersion, osMajor], doubles: [1, active.has('d') ? 1 : 0, active.has('w') ? 1 : 0, active.has('m') ? 1 : 0], indexes: [platform] });
}

async function readBody(request: Request): Promise<Uint8Array | null> {
  const length = request.headers.get('Content-Length');
  if (length && Number(length) > 131072) return null;
  if (!request.body) return new Uint8Array();
  const reader = request.body.getReader();
  const chunks: Uint8Array[] = [];
  let size = 0;
  while (true) {
    const { done, value } = await reader.read();
    if (done) break;
    size += value.length;
    if (size > 131072) {
      await reader.cancel();
      return null;
    }
    chunks.push(value);
  }
  const body = new Uint8Array(size);
  let offset = 0;
  for (const chunk of chunks) {
    body.set(chunk, offset);
    offset += chunk.length;
  }
  return body;
}

function validFeedback(value: unknown): value is Record<string, string> {
  if (!value || typeof value !== 'object' || Array.isArray(value)) return false;
  const data = value as Record<string, unknown>;
  const keys = ['category', 'message', 'contact', 'platform', 'appVersion', 'osMajor', 'diagnosticsText', 'crashSummary'];
  const required = (key: string, max: number) => typeof data[key] === 'string' && (data[key] as string).length <= max;
  const optional = (key: string, max: number) => data[key] === undefined || required(key, max);
  return Object.keys(data).every(key => keys.includes(key)) &&
    typeof data.category === 'string' && ['sync', 'bug', 'suggestion', 'other'].includes(data.category) &&
    required('message', 4000) && (data.message as string).trim().length > 0 &&
    optional('contact', 200) && typeof data.platform === 'string' && ['ios', 'android'].includes(data.platform) &&
    required('appVersion', 40) && required('osMajor', 20) && optional('diagnosticsText', 65536) && optional('crashSummary', 32768);
}

async function hash(value: string): Promise<string> {
  const digest = await crypto.subtle.digest('SHA-256', new TextEncoder().encode(value));
  return Array.from(new Uint8Array(digest), byte => byte.toString(16).padStart(2, '0')).join('');
}

async function increment(originUrl: string, key: string, limit: number, ttl: number): Promise<boolean> {
  const cache = caches.default;
  const cacheKey = new Request(new URL(`/__rl/${key}`, originUrl).toString());
  const existing = await cache.match(cacheKey);
  const count = existing ? Number(await existing.text()) : 0;
  if (count >= limit) return false;
  await cache.put(cacheKey, new Response(String(count + 1), { headers: { 'Cache-Control': `max-age=${ttl}` } }));
  return true;
}

async function rateAllowed(request: Request, env: Env, now: Date): Promise<boolean> {
  const iso = now.toISOString();
  const day = iso.slice(0, 10);
  const hour = iso.slice(0, 13);
  const ip = request.headers.get('CF-Connecting-IP') ?? 'unknown';
  const ipKey = await hash(`${hour}:${ip}`);
  const hourlyLimit = Number(env.FEEDBACK_IP_LIMIT_PER_HOUR) || 3;
  const dailyLimit = Number(env.FEEDBACK_DAILY_LIMIT) || 200;
  try {
    if (!await increment(request.url, `ip/${hour}/${ipKey}`, hourlyLimit, 3600)) return false;
    return await increment(request.url, `day/${day}`, dailyLimit, 86400);
  } catch {
    return true;
  }
}

function receiptId(now: Date): string {
  const alphabet = 'ABCDEFGHIJKLMNOPQRSTUVWXYZ23456789';
  const bytes = crypto.getRandomValues(new Uint8Array(4));
  const suffix = Array.from(bytes, byte => alphabet[byte % alphabet.length]).join('');
  return `FB-${now.toISOString().slice(2, 10).replaceAll('-', '')}-${suffix}`;
}

async function notify(url: string, receipt: string, platform: string, category: string): Promise<void> {
  try {
    const hostname = new URL(url).hostname.toLowerCase();
    // Both fields are allowlisted by validFeedback. Free text stays in private R2.
    const text = `反馈 ${receipt}\n${platform} · ${category}`;
    let body: unknown = { receiptId: receipt, platform, category };
    if (hostname === 'discord.com' || hostname.endsWith('.discord.com')) body = { content: text.slice(0, 2000), allowed_mentions: { parse: [] } };
    else if (hostname === 'open.feishu.cn' || hostname === 'open.larksuite.com') body = { msg_type: 'text', content: { text: text.replace(/</g, '&lt;').replace(/>/g, '&gt;') } };
    else if (hostname === 'oapi.dingtalk.com') body = { msgtype: 'text', text: { content: text } };
    await fetch(url, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) });
  } catch {
    // R2 remains the source of truth if notification fails.
  }
}

async function feedback(request: Request, env: Env, ctx: ExecutionContext): Promise<Response> {
  const body = await readBody(request);
  if (!body) return json({ error: 'Payload too large' }, 413);
  let data: unknown;
  try {
    data = JSON.parse(new TextDecoder('utf-8', { fatal: true, ignoreBOM: false }).decode(body));
  } catch {
    return json({ error: 'Invalid JSON' }, 400);
  }
  if (!validFeedback(data)) return json({ error: 'Invalid feedback' }, 400);
  const now = new Date();
  if (!await rateAllowed(request, env, now)) return json({ error: 'Rate limit exceeded' }, 429);
  const receipt = receiptId(now);
  const key = `feedback/${now.toISOString().slice(0, 7)}/${receipt}.json`;
  const stored = await env.EDGE_BUCKET.put(key, JSON.stringify(data), { onlyIf: { etagDoesNotMatch: '*' }, httpMetadata: { contentType: 'application/json' } });
  if (!stored) return json({ error: 'Receipt collision, please retry' }, 503);
  if (env.FEEDBACK_WEBHOOK_URL?.trim()) ctx.waitUntil(notify(env.FEEDBACK_WEBHOOK_URL.trim(), receipt, data.platform, data.category));
  return json({ receiptId: receipt }, 201);
}

export default {
  async fetch(request: Request, env: Env, ctx: ExecutionContext): Promise<Response> {
    const path = new URL(request.url).pathname;
    if (path === '/v1/catalog' || path.startsWith('/v1/catalog/')) {
      return serveCatalog(request, env.PUBLIC_CATALOG, ctx, path);
    }
    if (path === '/v1/bootstrap') {
      if (request.method !== 'GET') return new Response('Method not allowed', { status: 405, headers: { Allow: 'GET' } });
      const response = await serveObject(request, env, ctx, 'bootstrap/s1.json');
      if (response.status === 200 || response.status === 304) {
        try { recordMetrics(request, env); } catch { /* Metrics must never block bootstrap. */ }
      }
      return response;
    }
    const config = path.match(/^\/v1\/config\/(s\d+\.json)$/);
    const release = path.match(/^\/releases\/([A-Za-z0-9._-]+\.apk)$/);
    if (config || release) {
      if (request.method !== 'GET') return new Response('Method not allowed', { status: 405, headers: { Allow: 'GET' } });
      return config ? serveObject(request, env, ctx, `config/${config[1]}`) : serveObject(request, env, ctx, `releases/${release![1]}`, true);
    }
    if (path === '/v1/feedback') {
      if (request.method !== 'POST') return new Response('Method not allowed', { status: 405, headers: { Allow: 'POST' } });
      return feedback(request, env, ctx);
    }
    return new Response('Not found', { status: 404 });
  }
} satisfies ExportedHandler<Env>;
