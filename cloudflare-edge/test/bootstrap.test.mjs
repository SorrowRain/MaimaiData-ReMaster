import assert from 'node:assert/strict';
import test from 'node:test';
import worker from '../src/index.ts';

test('bootstrap counts only successful reads and survives unavailable metrics', async t => {
  const original = globalThis.caches;
  t.after(() => {
    if (original === undefined) delete globalThis.caches;
    else globalThis.caches = original;
  });
  globalThis.caches = { default: { match: async () => undefined, put: async () => {} } };
  let object = null;
  const points = [];
  const env = {
    EDGE_BUCKET: { get: async () => object },
    METRICS: { writeDataPoint: point => points.push(point) }
  };
  const read = (headers = {}) => worker.fetch(new Request('https://example.org/v1/bootstrap', { headers }),
    env, { waitUntil() {} });
  const telemetry = { 'X-App-Platform': 'ios', 'X-Active': 'd' };
  const cached = { 'If-None-Match': '"v1"' };
  assert.equal((await read(telemetry)).status, 404);
  assert.equal(points.length, 0);
  object = { body: '{}', httpEtag: '"v1"' };
  assert.equal((await read()).status, 200);
  assert.equal((await read(cached)).status, 304);
  assert.equal(points.length, 0);
  assert.equal((await read(telemetry)).status, 200);
  assert.equal((await read({ ...telemetry, ...cached })).status, 304);
  assert.deepEqual(points.map(point => point.doubles), [[1, 1, 0, 0], [1, 1, 0, 0]]);
  env.METRICS.writeDataPoint = () => { throw new Error('Offline'); };
  assert.equal((await read(telemetry)).status, 200);
});
