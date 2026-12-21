import assert from 'node:assert/strict';
import { mkdtemp, mkdir, rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { test } from 'node:test';
import { MemoryDb } from './memory-db.js';
import { createLocalApp } from '../local-app.js';
import { createApiHandler } from '../http-api.js';
import { localPages } from '../media.js';

test('local server hands the exact callback bytes to the shared payment handler', async t => {
  const raw = '{ "event": "invoice.paid", "order_id": "test" }';
  const app = createLocalApp((req, res) => {
    assert.equal(req.path, '/webhook/apiqris');
    assert.equal(req.rawBody.toString(), raw);
    assert.equal(req.body.order_id, 'test');
    res.sendStatus(200);
  });
  const server = app.listen(0, '127.0.0.1');
  t.after(() => new Promise(resolve => server.close(resolve)));
  await new Promise(resolve => server.once('listening', resolve));
  const target = `http://127.0.0.1:${server.address().port}`;
  const result = await fetch(target + '/webhook/apiqris', {
    method: 'POST', body: raw, headers: { 'Content-Type': 'application/json' }
  });
  assert.equal(result.status, 200);
  const health = await fetch(target + '/health');
  assert.deepEqual(await health.json(), { ok: true });
  assert.equal(health.headers.get('X-Library-Scheduler'), 'starting');
  app.locals.libraryReady = () => true;
  const ready = await fetch(target + '/health');
  assert.equal(ready.headers.get('X-Library-Scheduler'), 'ready');
});

test('local storage returns only allowed JPEG page objects', async t => {
  const root = await mkdtemp(join(tmpdir(), 'epustaka-local-test-'));
  t.after(() => rm(root, { recursive: true, force: true }));
  const dir = join(root, 'books', 'demo', 'version1');
  await mkdir(dir, { recursive: true });
  await writeFile(join(dir, '1.jpg'), 'image fixture');
  await writeFile(join(dir, 'original.pdf'), 'private document fixture');
  const getPage = localPages(root);
  const open = await getPage('books/demo/version1/1.jpg');
  assert.equal(await streamText(open()), 'image fixture');
  assert.equal(await getPage('books/demo/version1/original.pdf'), null);
  assert.equal(await getPage('books/demo/version1/../1.jpg'), null);
  assert.equal(await getPage('books/demo/version1/2.jpg'), null);
});

async function streamText(stream) {
  const chunks = [];
  for await (const chunk of stream) chunks.push(chunk);
  return Buffer.concat(chunks).toString();
}

test('admin PDF upload route requires admin token and forwards raw PDF bytes', async t => {
  let received = null;
  const handler = createApiHandler({
    db: {},
    verifyIdToken: async token => (token === 'admin-tok' ? { uid: 'a1', admin: true } : { uid: 'u1', admin: false }),
    openPage: async () => null,
    createPayments: () => ({ mode: 'sandbox' }),
    webhookPath: '/webhook/apiqris',
    publishBook: async (bookId, buf) => {
      received = { bookId, bytes: buf.toString('latin1') };
      return { published: true, bookId, totalPages: 3 };
    }
  });
  const app = createLocalApp(handler);
  const server = app.listen(0, '127.0.0.1');
  t.after(() => new Promise(resolve => server.close(resolve)));
  await new Promise(resolve => server.once('listening', resolve));
  const base = `http://127.0.0.1:${server.address().port}`;

  const forbidden = await fetch(`${base}/admin/books/book_1/pdf`, {
    method: 'POST',
    headers: { Authorization: 'Bearer user-tok', 'Content-Type': 'application/pdf' },
    body: '%PDF-1.4 sample'
  });
  assert.equal(forbidden.status, 403);

  const ok = await fetch(`${base}/admin/books/book_1/pdf`, {
    method: 'POST',
    headers: { Authorization: 'Bearer admin-tok', 'Content-Type': 'application/pdf' },
    body: '%PDF-1.4 sample'
  });
  assert.equal(ok.status, 200);
  assert.deepEqual(await ok.json(), { published: true, bookId: 'book_1', totalPages: 3 });
  assert.deepEqual(received, { bookId: 'book_1', bytes: '%PDF-1.4 sample' });
});

test('pendaftaran notifikasi hanya untuk akun yang terautentikasi dan logout melepas token', async t => {
  const db = new MemoryDb();
  const app = createLocalApp(createApiHandler({
    db, verifyIdToken: async uid => ({ uid }), createPayments: () => ({})
  }));
  const server = app.listen(0, '127.0.0.1');
  t.after(() => new Promise(resolve => server.close(resolve)));
  await new Promise(resolve => server.once('listening', resolve));
  const register = (uid, enabled) => fetch('http://127.0.0.1:' + server.address().port + '/library/device', {
    method: 'POST', headers: { 'Content-Type': 'application/json', ...(uid && { Authorization: 'Bearer ' + uid }) },
    body: JSON.stringify({ uid: 'reader', enabled, token: 'token'.repeat(30) })
  });
  assert.equal((await register(null, true)).status, 401);
  assert.equal((await register('other', true)).status, 400);
  assert.equal((await register('reader', true)).status, 200);
  assert.equal(db.values.size, 1);
  assert.equal((await register('reader', false)).status, 200);
  assert.equal(db.values.size, 0);
});

test('hanya admin dapat mengatur demo, pembaca hanya melihat durasinya sendiri', async t => {
  const db = new MemoryDb();
  db.values.set('users/reader', { nama: 'Demo' });
  const app = createLocalApp(createApiHandler({
    db, verifyIdToken: async uid => ({ uid, admin: uid === 'admin' }), createPayments: () => ({})
  }));
  const server = app.listen(0, '127.0.0.1');
  t.after(() => new Promise(resolve => server.close(resolve)));
  await new Promise(resolve => server.once('listening', resolve));
  const request = (uid, body, path = '/admin/library/demo') => fetch('http://127.0.0.1:' + server.address().port + path, {
    method: body ? 'POST' : 'GET',
    headers: { 'Content-Type': 'application/json', ...(uid && { Authorization: 'Bearer ' + uid }) },
    body: JSON.stringify(body)
  });
  const active = { enabled: true, userId: 'reader', regularSeconds: 90, quickSeconds: 15 };
  assert.equal((await request(null)).status, 401);
  assert.equal((await request('reader')).status, 403);
  assert.equal((await request('reader', active)).status, 403);
  for (const invalid of [{ enabled: 'true' }, { userId: 'missing' }, { regularSeconds: 0 },
    { quickSeconds: 3601 }, { regularSeconds: 12.1 }]) {
    assert.equal((await request('admin', { ...active, ...invalid })).status, 400);
  }
  assert.deepEqual(await (await request('admin')).json(),
    { enabled: false, userId: '', regularSeconds: 60, quickSeconds: 30 });
  assert.deepEqual(await (await request('admin', active)).json(), active);
  assert.deepEqual(await (await request('admin')).json(), active);
  const durations = async uid => (await request(uid, undefined, '/library/durations')).json();
  assert.deepEqual(await durations('reader'), { demo: true, regularSeconds: 90, quickSeconds: 15 });
  assert.deepEqual(await durations('other'), { demo: false });
  assert.deepEqual(await (await request('admin', { enabled: false })).json(), { ...active, enabled: false });
  assert.deepEqual(await durations('reader'), { demo: false });
});
