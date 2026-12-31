import assert from 'node:assert/strict';
import test from 'node:test';
import worker from '../src/index.ts';

const feedback = {
  platform: 'ios', category: 'sync', message: 'private-message', contact: 'private-contact',
  diagnosticsText: 'private-log', crashSummary: 'private-crash',
  appVersion: 'private-version', osMajor: 'private-system'
};

for (const host of ['notify.example.org', 'discord.com', 'open.feishu.cn', 'open.larksuite.com', 'oapi.dingtalk.com']) {
  test(`feedback for ${host} keeps free text in the bucket`, async t => {
    const sent = [];
    const writes = [];
    const pending = [];
    t.mock.method(globalThis, 'fetch', async (_, options) => {
      sent.push(options.body);
      return new Response();
    });
    const env = {
      EDGE_BUCKET: { put: async (key, body) => { writes.push({ key, body }); return {}; } },
      FEEDBACK_WEBHOOK_URL: `https://${host}/hook`
    };
    const request = new Request('https://edge.example.org/v1/feedback', {
      method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(feedback)
    });
    const response = await worker.fetch(request, env, { waitUntil: promise => pending.push(promise) });
    await Promise.all(pending);
    assert.equal(response.status, 201);
    const { receiptId } = await response.json();
    assert.equal(writes.length, 1);
    assert.ok(writes[0].key.endsWith(`/${receiptId}.json`));
    assert.deepEqual(JSON.parse(writes[0].body), feedback);
    assert.equal(sent.length, 1);
    assert.ok(sent[0].includes(receiptId));
    assert.doesNotMatch(sent[0], /private-/);
    if (host === 'notify.example.org') {
      assert.deepEqual(JSON.parse(sent[0]), { receiptId, platform: 'ios', category: 'sync' });
    }
  });
}
