import assert from 'node:assert/strict';
import { test } from 'node:test';
import { readerRequest } from '../reader.js';
import { sandboxPayments } from '../payments.js';

const document = fields => ({
  exists: Boolean(fields),
  get: field => fields?.[field]
});

function response() {
  return {
    code: 200,
    payload: null,
    status(code) { this.code = code; return this; },
    sendStatus(code) { return this.status(code); },
    json(payload) { this.payload = payload; return this; }
  };
}

test('guest preview stops at 20 percent and Plus requires a valid server entitlement', async () => {
  const fields = {
    books: { judul: 'Contoh' },
    bookMedia: { version: 'test-version', totalPages: 25 },
    memberships: { endsAt: Date.now() - 1 }
  };
  const db = {
    collection: name => ({
      doc: () => ({
        get: async () => document(fields[name]),
        collection: () => ({ doc: () => ({ get: async () => document({ page: 18 }) }) })
      })
    })
  };
  const storage = () => assert.fail('The storage should never open for these requests');
  const preview = response();
  await readerRequest(db, storage, { method: 'GET', query: { access: 'preview' } }, preview, '/reader/b', null);
  assert.equal(preview.payload.pages, 5);
  const sixth = response();
  await readerRequest(db, storage, { method: 'GET', query: { access: 'preview' } }, sixth, '/reader/b/page/6', null);
  assert.equal(sixth.code, 403);
  const denied = response();
  await readerRequest(db, storage, { method: 'GET', query: { access: 'plus' } }, denied, '/reader/b', { uid: 'reader' });
  assert.equal(denied.code, 403);
  fields.memberships.endsAt = Date.now() + 60_000;
  const allowed = response();
  await readerRequest(db, storage, { method: 'GET', query: { access: 'plus' } }, allowed, '/reader/b', { uid: 'reader' });
  assert.equal(allowed.payload.pages, 25);
  assert.equal(allowed.payload.savedPage, 18);
});

test('webhook with a mismatched signature never reads or creates a payment', async () => {
  const previous = process.env.ENABLE_QRIS_SANDBOX;
  process.env.ENABLE_QRIS_SANDBOX = 'true';
  try {
    const db = { collection: () => ({ doc: () => assert.fail('A forged notification touched payment data') }) };
    const provider = sandboxPayments(db, 'test-server-key');
    assert.equal(await provider.webhook({
      order_id: 'ep-00000000-0000-0000-0000-000000000001',
      status_code: '200', gross_amount: '90000.00', signature_key: '0'.repeat(128)
    }), false);
  } finally {
    if (previous === undefined) delete process.env.ENABLE_QRIS_SANDBOX;
    else process.env.ENABLE_QRIS_SANDBOX = previous;
  }
});
