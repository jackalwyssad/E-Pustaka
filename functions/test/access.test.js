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

test('Plus page fetch records history metadata immediately and caches page bytes without bypassing expiry', async () => {
  const { PassThrough, Readable } = await import('node:stream');
  const progressDocs = new Map();
  const events = new Map();
  let endsAt = Date.now() + 60_000;
  let openCalls = 0;

  const db = {
    collection: name => ({
      doc: id => {
        if (name === 'books') {
          return { get: async () => document({ judul: 'Laskar Pelangi', urlSampul: 'https://img/cover.jpg', penulis: 'Andrea Hirata', jumlahHalaman: 120 }) };
        }
        if (name === 'bookMedia') {
          return { get: async () => document({ version: 'v-cache-test', totalPages: 120 }) };
        }
        if (name === 'memberships') {
          return { get: async () => document({ endsAt }) };
        }
        if (name === 'readingEvents') {
          return {
            create: async data => {
              if (events.has(id)) throw Object.assign(new Error('exists'), { code: 6 });
              events.set(id, data);
            }
          };
        }
        if (name === 'readingProgress') {
          return {
            collection: () => ({
              doc: bookId => ({
                get: async () => document(progressDocs.get(`${id}/${bookId}`)),
                set: async (data, _opts) => {
                  const prev = progressDocs.get(`${id}/${bookId}`) || {};
                  progressDocs.set(`${id}/${bookId}`, { ...prev, ...data });
                }
              }),
              orderBy: () => ({
                limit: () => ({
                  get: async () => ({
                    docs: [...progressDocs.entries()]
                      .filter(([k]) => k.startsWith(`${id}/`))
                      .map(([k, v]) => ({ id: k.split('/')[1], get: field => v[field] }))
                  })
                })
              })
            })
          };
        }
        return { get: async () => document(null) };
      }
    })
  };

  const sampleJpg = Buffer.from([0xff, 0xd8, 0xff, 0xe0, 0x11, 0x22, 0xff, 0xd9]);
  const openPage = async () => {
    openCalls++;
    return () => Readable.from([sampleJpg]);
  };

  function streamResponse() {
    const out = new PassThrough();
    const chunks = [];
    out.on('data', c => chunks.push(c));
    out.code = 200;
    out.contentType = '';
    out.status = code => { out.code = code; return out; };
    out.sendStatus = code => out.status(code);
    out.type = t => { out.contentType = t; return out; };
    out.json = payload => { out.payload = payload; return out; };
    out.bytes = () => Buffer.concat(chunks);
    return out;
  }

  const first = streamResponse();
  await readerRequest(db, openPage, { method: 'GET', query: { access: 'plus' } }, first, '/reader/book-plus-1/page/1', { uid: 'u-plus' });
  assert.equal(first.code, 200);
  assert.deepEqual(first.bytes(), sampleJpg);
  assert.equal(openCalls, 1);

  // Second request for the same page hits the server buffer cache without calling openPage again
  const second = streamResponse();
  await readerRequest(db, openPage, { method: 'GET', query: { access: 'plus' } }, second, '/reader/book-plus-1/page/1', { uid: 'u-plus' });
  assert.equal(second.code, 200);
  assert.deepEqual(second.bytes(), sampleJpg);
  assert.equal(openCalls, 1);

  // History immediately contains the Plus-read book with enriched cover, author, and totalPages
  const hist = response();
  await readerRequest(db, openPage, { method: 'GET', query: {} }, hist, '/reader/history', { uid: 'u-plus' });
  assert.equal(hist.payload.books.length, 1);
  assert.equal(hist.payload.books[0].id, 'book-plus-1');
  assert.equal(hist.payload.books[0].coverUrl, 'https://img/cover.jpg');
  assert.equal(hist.payload.books[0].author, 'Andrea Hirata');
  assert.equal(hist.payload.books[0].totalPages, 120);
  assert.equal(hist.payload.books[0].page, 1);

  // Expired membership still gets 403 even when the page is cached
  endsAt = Date.now() - 1;
  const expired = streamResponse();
  await readerRequest(db, openPage, { method: 'GET', query: { access: 'plus' } }, expired, '/reader/book-plus-1/page/1', { uid: 'u-plus' });
  assert.equal(expired.code, 403);
});
