import assert from 'node:assert/strict';
import { mkdtemp, mkdir, rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { test } from 'node:test';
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
