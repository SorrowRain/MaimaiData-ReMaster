import assert from 'node:assert/strict';
import test from 'node:test';
import worker from '../src/index.ts';

const manifest = '/v1/catalog/manifest.json';
const digest = '0123456789abcdef'.repeat(4);
const object = '/v1/catalog/objects/' + digest;
const etag = '"revision-1"';
const sample = new Uint8Array([0, 255, 1, 2]);
const metadata = { httpEtag: etag, size: sample.length, httpMetadata: { contentType: 'text/html' } };

function fixture(t) {
  const original = globalThis.caches;
  t.after(() => {
    if (original === undefined) delete globalThis.caches;
    else globalThis.caches = original;
  });
  const entries = new Map();
  const cache = {
    match: t.mock.fn(async key => {
      const entry = entries.get(key.url);
      return entry && new Response(entry.bytes, { headers: entry.headers });
    }),
    put: t.mock.fn(async (key, response) => {
      entries.set(key.url, { bytes: await response.bytes(), headers: response.headers });
    })
  };
  globalThis.caches = { default: cache };
  const bucket = {
    get: t.mock.fn(async () => ({ ...metadata, body: new Response(sample).body })),
    head: t.mock.fn(async () => metadata)
  };
  const env = {
    PUBLIC_CATALOG: bucket,
    EDGE_BUCKET: { get: t.mock.fn(), put: t.mock.fn() },
    METRICS: { writeDataPoint: t.mock.fn() }
  };
  async function read(path, method = 'GET', headers = {}) {
    const pending = [];
    const response = await worker.fetch(new Request('https://example.org' + path, { method, headers }),
      env, { waitUntil: promise => pending.push(promise) });
    await Promise.all(pending);
    return response;
  }
  return { env, bucket, cache, entries, read };
}

test('manifest aliases share one clean GET cache key and collect no telemetry', async t => {
  const { read, cache, bucket, entries, env } = fixture(t);
  const requestHeaders = { 'X-App-Platform': 'ios', Cookie: 'test=value', Authorization: 'test' };
  const first = await read('/v1/catalog?test=ignored', 'GET', requestHeaders);
  const hit = await read(manifest);
  for (const response of [first, hit]) {
    assert.equal(response.status, 200);
    assert.equal(response.headers.get('Content-Type'), 'application/json; charset=utf-8');
    assert.equal(response.headers.get('Cache-Control'), 'public, max-age=60');
    assert.equal(response.headers.get('X-Content-Type-Options'), 'nosniff');
    assert.equal(response.headers.get('ETag'), etag);
    assert.deepEqual(await response.bytes(), sample);
  }
  assert.deepEqual(bucket.get.mock.calls.map(c => c.arguments), [[manifest.slice(1)]]);
  assert.equal(entries.size, 1);
  assert.equal(cache.put.mock.callCount(), 1);
  for (const call of [...cache.match.mock.calls, ...cache.put.mock.calls]) {
    const [key] = call.arguments;
    assert.equal(key.method, 'GET');
    assert.equal(new URL(key.url).search, '');
    assert.deepEqual([...key.headers], []);
  }
  assert.equal(env.METRICS.writeDataPoint.mock.callCount(), 0);
  assert.equal(env.EDGE_BUCKET.get.mock.callCount(), 0);
});

test('a zone browser TTL on a cached manifest cannot extend its public lifetime', async t => {
  const { read, entries, bucket } = fixture(t);
  await (await read(manifest)).bytes();
  const entry = [...entries.values()][0];
  entry.headers.set('Cache-Control', 'public, max-age=14400');
  entry.headers.set('Age', '37');
  for (const method of ['GET', 'HEAD']) {
    for (const conditional of [false, true]) {
      const response = await read('/v1/catalog', method, conditional ? { 'If-None-Match': etag } : {});
      assert.equal(response.status, conditional ? 304 : 200);
      assert.equal(response.headers.get('Cache-Control'), 'public, max-age=60');
      assert.equal(response.headers.get('Age'), '37');
      assert.equal(response.headers.get('ETag'), etag);
      if (conditional || method === 'HEAD') assert.equal(response.body, null);
      else assert.deepEqual(await response.bytes(), sample);
    }
  }
  assert.equal(bucket.get.mock.callCount(), 1);
  assert.equal(bucket.head.mock.callCount(), 0);
});

test('immutable object keys retain the extension, type and bytes on a miss and hit', async t => {
  const { read, bucket, entries } = fixture(t);
  const types = { json: 'application/json; charset=utf-8', png: 'image/png', jpg: 'image/jpeg',
    webp: 'image/webp', zip: 'application/zip' };
  for (const [ext, type] of Object.entries(types)) {
    const path = object + '.' + ext;
    for (const response of [await read(path), await read(path)]) {
      assert.equal(response.status, 200);
      assert.equal(response.headers.get('Content-Type'), type);
      assert.equal(response.headers.get('Cache-Control'), 'public, max-age=31536000, immutable');
      assert.equal(response.headers.get('X-Content-Type-Options'), 'nosniff');
      assert.equal(response.headers.get('ETag'), etag);
      assert.deepEqual(await response.bytes(), sample);
    }
  }
  assert.equal(entries.size, 5);
  assert.deepEqual(bucket.get.mock.calls.map(c => c.arguments[0]),
    Object.keys(types).map(ext => object.slice(1) + '.' + ext));
});

for (const path of [manifest, object + '.png']) {
  test('HEAD and conditional reads on cold and warm caches for ' + path, async t => {
    const { read, bucket, cache } = fixture(t);
    for (const warm of [false, true]) {
      const head = await read(path, 'HEAD');
      assert.equal(head.status, 200);
      assert.equal(head.body, null);
      assert.equal(head.headers.get('ETag'), etag);
      assert.equal(head.headers.get('Content-Length'), String(sample.length));
      assert.equal(bucket.get.mock.callCount(), warm ? 1 : 0);
      for (const [method, value] of [['HEAD', '*'], ['GET', '"other", W/' + etag]]) {
        const response = await read(path, method, { 'If-None-Match': value });
        assert.equal(response.status, 304);
        assert.equal(response.body, null);
        assert.equal(response.headers.get('ETag'), etag);
        assert.equal(response.headers.get('Cache-Control'), head.headers.get('Cache-Control'));
      }
      assert.equal(cache.put.mock.callCount(), 1);
      assert.equal((await read(path, 'GET', { 'If-None-Match': etag })).status, 304);
      const changed = await read(path, 'GET', { 'If-None-Match': '"old"' });
      assert.equal(changed.status, 200);
      assert.deepEqual(await changed.bytes(), sample);
    }
    assert.deepEqual(bucket.head.mock.calls.map(c => c.arguments[0]), [path.slice(1), path.slice(1)]);
    assert.equal(bucket.get.mock.callCount(), 1);
    assert.equal(cache.put.mock.callCount(), 1);
  });
}

test('rejects unknown paths and write methods before touching cache or either bucket', async t => {
  const { read, cache, bucket, env } = fixture(t);
  for (const path of [
    '/v1/catalog/', '/v1/catalog/config/s1.json', '/v1/catalog/feedback/a.json',
    '/v1/catalog/releases/a.apk', '/v1/catalog/manifest.json/', '/v1/catalog/objects/',
    object.slice(0, -1) + '.png', object + '1.png', '/v1/catalog/objects/' + digest.toUpperCase() + '.png',
    object + '.PNG', object + '.jpeg', object + '.html', object + '.json/extra',
    object + '%2Ejson', object + '%2Ffile.png', '/v1/catalog/objects/%2E%2E%2Fconfig/s1.json'
  ]) {
    const response = await read(path);
    assert.equal(response.status, 404, path);
    assert.equal(response.headers.get('Cache-Control'), 'no-store');
  }
  for (const method of ['POST', 'PUT', 'DELETE', 'PATCH', 'OPTIONS']) {
    const response = await read(object + '.json', method);
    assert.equal(response.status, 405);
    assert.equal(response.headers.get('Allow'), 'GET, HEAD');
    assert.equal(response.headers.get('Cache-Control'), 'no-store');
  }
  for (const mock of [cache.match, cache.put, bucket.get, bucket.head, env.EDGE_BUCKET.get, env.EDGE_BUCKET.put]) {
    assert.equal(mock.mock.callCount(), 0);
  }
});

test('a missing public binding disables even warm responses and never falls back to EDGE_BUCKET', async t => {
  const { read, cache, env } = fixture(t);
  await (await read(manifest)).bytes();
  delete env.PUBLIC_CATALOG;
  for (const path of ['/v1/catalog', manifest, object + '.zip']) {
    for (const method of ['GET', 'HEAD', 'POST']) {
      const response = await read(path, method);
      assert.equal(response.status, 404);
      assert.equal(response.headers.get('Cache-Control'), 'no-store');
      assert.equal(response.body, null);
    }
  }
  assert.equal(cache.match.mock.callCount(), 1);
  assert.equal(env.EDGE_BUCKET.get.mock.callCount(), 0);
});

test('bootstrap, config and APK reads remain isolated from public objects', async t => {
  const { read, env, entries, bucket } = fixture(t);
  env.EDGE_BUCKET.get.mock.mockImplementation(async key => ({ body: key, httpEtag: '"legacy"' }));
  const paths = { '/v1/bootstrap': 'bootstrap/s1.json', '/v1/config/s1.json': 'config/s1.json',
    '/releases/example.apk': 'releases/example.apk' };
  for (const [path, key] of Object.entries(paths)) {
    assert.equal(await (await read(path)).text(), key);
    assert.equal((await read(path, 'HEAD')).status, 405);
  }
  assert.deepEqual(await (await read(manifest)).bytes(), sample);
  assert.deepEqual(await (await read(object + '.json')).bytes(), sample);
  assert.equal(bucket.get.mock.callCount(), 2);
  assert.equal(entries.size, 4);
  for (const key of entries.keys()) assert.equal((await read(new URL(key).pathname)).status, 404);
});

test('absent, failed, empty and oversized manifest reads never populate the cache', async t => {
  const { read, bucket, cache } = fixture(t);
  for (const [status, result] of [[404, null], [503, new Error('r2')], [502, 0], [502, 256 * 1024 + 1]]) {
    const load = async () => {
      if (result === null) return null;
      if (result instanceof Error) throw result;
      return { ...metadata, size: result, body: new Response(sample).body };
    };
    bucket.get.mock.mockImplementation(load);
    bucket.head.mock.mockImplementation(load);
    for (const method of ['GET', 'HEAD']) {
      const response = await read(manifest, method, { 'If-None-Match': '*' });
      assert.equal(response.status, status);
      assert.equal(response.body, null);
      assert.equal(response.headers.get('Cache-Control'), 'no-store');
    }
  }
  assert.equal(cache.put.mock.callCount(), 0);
});

test('non-200 cache entries, lookup errors and failed cache fills do not mask R2', async t => {
  const { read, cache } = fixture(t);
  cache.match.mock.mockImplementation(async () => { throw new Error('cache lookup'); });
  cache.match.mock.mockImplementationOnce(async () => new Response('error', { status: 503 }));
  cache.put.mock.mockImplementation(async () => { throw new Error('cache write'); });
  for (const path of [manifest, object + '.webp']) {
    assert.deepEqual(await (await read(path)).bytes(), sample);
  }
  delete globalThis.caches;
  assert.deepEqual(await (await read(manifest)).bytes(), sample);
});

test('large packs pass through without a buffered copy or cache fill', async t => {
  const { read, bucket, cache } = fixture(t);
  const body = new ReadableStream({}, { highWaterMark: 0 });
  bucket.get.mock.mockImplementation(async () => ({ ...metadata, size: 64 * 1024 * 1024, body }));
  const response = await read(object + '.zip');
  assert.equal(response.status, 200);
  assert.equal(response.body, body);
  assert.equal(response.headers.get('Content-Type'), 'application/zip');
  assert.equal(response.headers.get('Cache-Control'), 'public, max-age=31536000, immutable');
  assert.equal(cache.put.mock.callCount(), 0);
  await response.body.cancel();
});
