import assert from 'node:assert/strict';
import { createHash, createHmac } from 'node:crypto';
import { test } from 'node:test';
import { once } from 'node:events';
import { PERIOD } from '../domain.js';
import { paymentService, sandboxPayments } from '../payments.js';
import { apiqrisConnector, configuredApiQris } from '../apiqris.js';
import { createApiHandler } from '../http-api.js';
import { createLocalApp } from '../local-app.js';

test('QRIS sandbox settlement activates Plus once and a full refund revokes it', async () => {
  const previous = process.env.ENABLE_QRIS_SANDBOX;
  process.env.ENABLE_QRIS_SANDBOX = 'true';
  const key = 'integration-test-only';
  const db = new MemoryDb();
  const transaction = 'd768cc0e-551a-47dd-b4ce-9251be3da552';
  const source = {
    transaction_id: transaction, payment_type: 'qris', gross_amount: '90000.00',
    currency: 'IDR', fraud_status: 'accept', status_code: '201', transaction_status: 'pending'
  };
  const provider = sandboxPayments(db, key, async (url, init) => {
    assert.ok(url.startsWith('https://api.sandbox.midtrans.com/'));
    if (init.method === 'POST') {
      const request = JSON.parse(init.body);
      assert.equal(request.transaction_details.gross_amount, 90_000);
      source.order_id = request.transaction_details.order_id;
      return Response.json({ ...source, actions: [{
        name: 'generate-qr-code', url: `https://api.sandbox.midtrans.com/v2/qris/${transaction}/qr-code`
      }] });
    }
    return Response.json(source);
  });
  const webhook = () => {
    const { order_id, status_code, gross_amount } = source;
    const signature_key = createHash('sha512').update(order_id + status_code + gross_amount + key).digest('hex');
    return provider.webhook({ order_id, status_code, gross_amount, signature_key });
  };
  try {
    const order = await provider.create('reader');
    assert.equal(order.status, 'pending');
    assert.equal((await provider.create('reader')).id, order.id);
    assert.ok(order.qrUrl.includes(transaction));
    assert.equal(db.values.get('memberships/reader'), undefined);
    source.status_code = '200';
    source.transaction_status = 'settlement';
    assert.equal(await webhook(), true);
    const access = db.values.get('memberships/reader');
    assert.equal(access.endsAt - access.startsAt, PERIOD);
    assert.equal(await webhook(), true);
    assert.equal(db.values.get('memberships/reader').endsAt, access.endsAt);
    assert.equal(db.values.get('paymentCustomers/reader').openOrder, null);
    source.transaction_status = 'refund';
    assert.equal(await webhook(), true);
    assert.equal(db.values.get('memberships/reader').endsAt, 0);
    assert.equal(db.values.get(`paymentRefunds/${order.id}-90000`).amount, 90_000);
  } finally {
    if (previous === undefined) delete process.env.ENABLE_QRIS_SANDBOX;
    else process.env.ENABLE_QRIS_SANDBOX = previous;
  }
});

test('APIQris checks the invoice through its API and credits the right live account once', async () => {
  const db = new MemoryDb();
  const secret = 'apiqris-integration-test';
  const invoice = {
    id: 'qr_test',
    amount: 90_000,
    unique_code: -20,
    total_amount: 89_980,
    status: 'pending',
    qr_image_url: 'https://app.apiqris.com/v1/qr/qr_test.png',
    expires_at: new Date(Date.now() + 900_000).toISOString()
  };
  let checks = 0;
  const connector = apiqrisConnector({
    mode: 'live', checkout: true, key: 'AQ_LIVE_mocked', secret, maxDifference: 99,
    request: async (url, options) => {
      if (options.method === 'POST') {
        assert.equal(url, 'https://app.apiqris.com/v1/invoices');
        const payload = JSON.parse(options.body);
        assert.equal(payload.amount, 90_000);
        invoice.order_id = payload.order_id;
      } else {
        assert.equal(url, `https://app.apiqris.com/v1/invoices/${invoice.order_id}`);
        checks++;
      }
      return Response.json(invoice);
    }
  });
  const service = paymentService(db, connector);
  const order = await service.create('reader');
  assert.equal(order.status, 'pending');
  assert.equal(order.totalAmount, 89_980);
  assert.equal(db.values.get('liveMemberships/reader'), undefined);
  const webhook = async () => {
    const payload = { order_id: order.id, event: 'invoice.paid' };
    const raw = Buffer.from(JSON.stringify(payload));
    const now = Math.floor(Date.now() / 1000);
    const digest = createHmac('sha256', secret).update(`${now}.`).update(raw).digest('hex');
    assert.equal(await service.webhook(payload, { raw, signature: `t=${now},v1=${digest}` }), true);
  };
  await webhook();
  assert.equal(db.values.get('liveMemberships/reader'), undefined);
  invoice.status = 'paid';
  invoice.paid_at = new Date().toISOString();
  await webhook();
  const active = db.values.get('liveMemberships/reader');
  assert.equal(active.endsAt - active.startsAt, PERIOD);
  await webhook();
  assert.equal(db.values.get('liveMemberships/reader').endsAt, active.endsAt);
  assert.equal(db.values.get('memberships/reader'), undefined);
  assert.equal(db.values.get(`paymentOrders/${order.id}`).totalAmount, 89_980);
  assert.ok(checks >= 3);
});

test('APIQris live responses support a configured price and settle using the original order amount', async () => {
  const db = new MemoryDb();
  const secret = 'live-contract-test';
  const id = 'abe80c4e-430a-4671-9cab-31be0784a0d6';
  const callbackUrl = 'https://library.example.test/webhook/apiqris';
  const qrUrl = `https://app.apiqris.com/api/public/invoices/${id}/qr.png`;
  const env = {
    APIQRIS_MODE: 'live', ENABLE_APIQRIS_CHECKOUT: 'true', APIQRIS_PLUS_PRICE: '1000',
    APIQRIS_CALLBACK_URL: callbackUrl, APIQRIS_UNIQUE_MODE: 'add', APIQRIS_MAX_PRICE_DIFFERENCE: '999'
  };
  const invoice = {
    id, mode: 'live', amount: 1000, unique_code: 496, total_amount: 1496,
    status: 'pending', qr_image_url: qrUrl, expires_at: new Date(Date.now() + 900_000).toISOString()
  };
  const mockRequest = async (_url, options) => {
    if (options.method === 'POST') {
      const order = JSON.parse(options.body);
      assert.equal(order.amount, 1000);
      assert.equal(order.callback_url, callbackUrl);
      invoice.ref_id = order.order_id;
    }
    return Response.json({ data: invoice });
  };
  const service = configuredApiQris(db, 'AQ_LIVE_example', secret, env, mockRequest);
  assert.equal((await service.state('reader')).price, 1000);
  const order = await service.create('reader');
  assert.equal(order.amount, 1000);
  assert.equal(order.totalAmount, 1496);
  assert.equal(order.qrUrl, qrUrl);
  assert.equal(order.status, 'pending');

  const afterPriceChange = configuredApiQris(db, 'AQ_LIVE_example', secret, {
    ...env, APIQRIS_PLUS_PRICE: '90000', APIQRIS_UNIQUE_MODE: '', APIQRIS_MAX_PRICE_DIFFERENCE: '0'
  }, mockRequest);
  assert.equal((await afterPriceChange.state('reader')).price, 90_000);
  invoice.status = 'paid';
  invoice.paid_amount = 1496;
  const payload = { event: 'invoice.paid', data: { ref_id: order.id } };
  const raw = Buffer.from(JSON.stringify(payload));
  const now = Math.floor(Date.now() / 1000);
  const signature = createHmac('sha256', secret).update(`${now}.`).update(raw).digest('hex');
  assert.equal(await afterPriceChange.webhook(payload, { raw, signature: `t=${now},v1=${signature}` }), true);
  const membership = db.values.get('liveMemberships/reader');
  assert.equal(membership.endsAt - membership.startsAt, PERIOD);
  assert.equal(db.values.get(`paymentOrders/${order.id}`).totalAmount, 1496);
});

test('admin price changes reach new promos and orders while open orders keep their amount', async t => {
  const db = new MemoryDb();
  const invoices = new Map();
  const provider = {
    name: 'apiqris', mode: 'live', enabled: true, checkout: true, maxPrice: 9_999_001,
    create: async order => {
      const invoice = { status: 'pending', providerId: order.id, totalAmount: order.amount, qrUrl: 'fixture' };
      invoices.set(order.id, invoice);
      return invoice;
    },
    lookup: id => invoices.get(id),
    normalize: invoice => invoice
  };
  const payments = paymentService(db, provider, 1000);
  const app = createLocalApp(createApiHandler({
    db, createPayments: () => payments, verifyIdToken: async token => ({ uid: token, admin: token === 'admin' })
  }));
  const server = app.listen(0, '127.0.0.1');
  t.after(() => new Promise(resolve => server.close(resolve)));
  await once(server, 'listening');
  const base = `http://127.0.0.1:${server.address().port}`;
  const call = (path, token, body) => fetch(base + path, {
    method: body == null ? 'GET' : 'POST',
    headers: { ...(token && { Authorization: `Bearer ${token}` }), ...(body && { 'Content-Type': 'application/json' }) },
    ...(body && { body: JSON.stringify(body) })
  });
  const route = '/admin/plus/price';
  assert.equal((await call(route)).status, 401);
  assert.equal((await call(route, 'reader')).status, 403);
  assert.equal((await call(route, 'reader', { price: 90_000, admin: true })).status, 403);
  assert.deepEqual(await (await call(route, 'admin')).json(), {
    price: 1000, minimum: 1000, maximum: 9_999_001, mode: 'live'
  });
  for (const price of [999, 1000.25, '90000', 10_000_000]) {
    assert.equal((await call(route, 'admin', { price })).status, 400);
  }
  assert.deepEqual(await (await call('/plus/promo', 'reader', {})).json(), { show: true, price: 1000 });
  const previous = await (await call('/plus/order', 'reader', { expectedPrice: 1000 })).json();
  assert.equal(previous.amount, 1000);

  const saved = await call(route, 'admin', { price: 90_000 });
  assert.equal(saved.status, 200);
  assert.equal((await saved.json()).price, 90_000);
  assert.equal(db.values.get('paymentSettings/live').updatedBy, 'admin');
  assert.equal((await (await call('/plus/promo', 'reader', {})).json()).show, false);
  assert.deepEqual(await (await call('/plus/promo', 'reader')).json(), { show: true, price: 90_000 });
  assert.deepEqual(await (await call('/plus/promo', 'new-reader')).json(), { show: true, price: 90_000 });
  assert.deepEqual(await (await call('/plus/promo', 'new-reader')).json(), { show: true, price: 90_000 });
  assert.equal(db.values.has('plusPromos/new-reader'), false);
  const viewed = await call('/plus/promo', 'new-reader', { displayed: true });
  assert.equal(viewed.status, 200);
  assert.equal(db.values.get('plusPromos/new-reader').version, 2);
  assert.equal((await (await call('/plus/promo', 'new-reader')).json()).show, false);
  assert.equal((await (await call('/plus/promo', 'new-reader', {})).json()).show, false);
  db.values.set('liveMemberships/plus-reader', { endsAt: Date.now() + PERIOD });
  assert.equal((await (await call('/plus/promo', 'plus-reader')).json()).show, false);
  assert.equal((await (await call('/plus/promo', 'admin')).json()).show, false);
  const next = await (await call('/plus', 'reader')).json();
  assert.equal(next.price, 90_000);
  assert.equal(next.current.id, previous.id);
  assert.equal(next.current.amount, 1000);
  assert.equal((await call('/plus/order', 'new-reader', { expectedPrice: 1000 })).status, 409);
  assert.equal((await (await call('/plus/order', 'new-reader', { expectedPrice: 90_000 })).json()).amount, 90_000);
  assert.equal((await paymentService(db, { ...provider, mode: 'sandbox' }, 1000).state('reader')).price, 1000);

  // Admin manual confirmation activates Plus once and rejects non-admin callers
  const pending = await (await call('/plus/order', 'manual-reader', { expectedPrice: 90_000 })).json();
  assert.equal(pending.status, 'pending');
  assert.equal((await call(`/admin/plus/order/${pending.id}/confirm`, 'manual-reader', {})).status, 403);
  const confirmed = await call(`/admin/plus/order/${pending.id}/confirm`, 'admin', {});
  assert.equal(confirmed.status, 200);
  const confirmedBody = await confirmed.json();
  assert.equal(confirmedBody.status, 'paid');
  const firstEndsAt = db.values.get('liveMemberships/manual-reader').endsAt;
  assert.equal(firstEndsAt - db.values.get('liveMemberships/manual-reader').startsAt, PERIOD);
  assert.equal(db.values.get(`paymentOrders/${pending.id}`).confirmedManually, true);
  assert.equal(db.values.get(`paymentOrders/${pending.id}`).confirmedBy, 'admin');
  // Re-confirming is idempotent and does not double-credit
  assert.equal((await call(`/admin/plus/order/${pending.id}/confirm`, 'admin', {})).status, 200);
  assert.equal(db.values.get('liveMemberships/manual-reader').endsAt, firstEndsAt);

  // Expired open order is automatically expired and replaced when creating a new order
  const stale = await (await call('/plus/order', 'expired-reader', { expectedPrice: 90_000 })).json();
  db.values.get(`paymentOrders/${stale.id}`).expiresAt = Date.now() - 1_000;
  const replacement = await (await call('/plus/order', 'expired-reader', { expectedPrice: 90_000 })).json();
  assert.notEqual(replacement.id, stale.id);
  assert.equal(db.values.get(`paymentOrders/${stale.id}`).status, 'expired');
  assert.equal(replacement.status, 'pending');
});

test('user can upload payment proof JPEG and admin can view, reject, or confirm it', async t => {
  const db = new MemoryDb();
  const savedProofs = new Map();
  const provider = {
    name: 'apiqris', mode: 'live', enabled: true, checkout: true, maxPrice: 9_999_001,
    create: async order => ({ status: 'pending', providerId: order.id, totalAmount: order.amount, qrUrl: 'fixture' }),
    lookup: async () => null,
    normalize: invoice => invoice
  };
  const payments = paymentService(db, provider, 2000);
  const { Readable } = await import('node:stream');
  const app = createLocalApp(createApiHandler({
    db,
    createPayments: () => payments,
    verifyIdToken: async token => ({ uid: token, admin: token === 'admin' }),
    saveProof: async (key, buf) => { savedProofs.set(key, Buffer.from(buf)); },
    openProof: async key => savedProofs.has(key) ? () => Readable.from([savedProofs.get(key)]) : null
  }));
  const server = app.listen(0, '127.0.0.1');
  t.after(() => new Promise(resolve => server.close(resolve)));
  await once(server, 'listening');
  const base = `http://127.0.0.1:${server.address().port}`;

  const created = await (await fetch(`${base}/plus/order`, {
    method: 'POST',
    headers: { Authorization: 'Bearer buyer1', 'Content-Type': 'application/json' },
    body: JSON.stringify({ expectedPrice: 2000 })
  })).json();

  // Reject non-JPEG bytes
  const invalidUpload = await fetch(`${base}/plus/order/${created.id}/proof`, {
    method: 'POST',
    headers: { Authorization: 'Bearer buyer1', 'Content-Type': 'image/jpeg' },
    body: Buffer.from('not-a-jpeg')
  });
  assert.equal(invalidUpload.status, 400);

  // Reject another user trying to upload proof for buyer1's order
  const fakeJpeg = Buffer.from([0xff, 0xd8, 0xff, 0xe0, 0x00, 0x10, 0x4a, 0x46]);
  const wrongOwner = await fetch(`${base}/plus/order/${created.id}/proof`, {
    method: 'POST',
    headers: { Authorization: 'Bearer buyer2', 'Content-Type': 'image/jpeg' },
    body: fakeJpeg
  });
  assert.equal(wrongOwner.status, 404);

  // Valid upload by owner succeeds and does not leak proofKey
  const uploadRes = await fetch(`${base}/plus/order/${created.id}/proof`, {
    method: 'POST',
    headers: {
      Authorization: 'Bearer buyer1',
      'Content-Type': 'image/jpeg',
      'X-Proof-Note': encodeURIComponent('Transfer via GoPay 08:12')
    },
    body: fakeJpeg
  });
  assert.equal(uploadRes.status, 200);
  const uploadedBody = await uploadRes.json();
  assert.ok(uploadedBody.proofUploadedAt > 0);
  assert.equal(uploadedBody.proofNote, 'Transfer via GoPay 08:12');
  assert.equal(uploadedBody.proofKey, undefined);

  // Non-admin cannot view proof
  const forbiddenView = await fetch(`${base}/admin/plus/order/${created.id}/proof`, {
    headers: { Authorization: 'Bearer buyer1' }
  });
  assert.equal(forbiddenView.status, 403);

  // Admin can stream the exact uploaded JPEG bytes
  const adminView = await fetch(`${base}/admin/plus/order/${created.id}/proof`, {
    headers: { Authorization: 'Bearer admin' }
  });
  assert.equal(adminView.status, 200);
  assert.match(adminView.headers.get('content-type'), /image\/jpeg/);
  assert.deepEqual(Buffer.from(await adminView.arrayBuffer()), fakeJpeg);

  // Admin rejects proof with reason
  const rejectRes = await fetch(`${base}/admin/plus/order/${created.id}/reject-proof`, {
    method: 'POST',
    headers: { Authorization: 'Bearer admin', 'Content-Type': 'application/json' },
    body: JSON.stringify({ reason: 'Nominal tidak terlihat jelas' })
  });
  assert.equal(rejectRes.status, 200);
  assert.equal((await rejectRes.json()).proofRejectedReason, 'Nominal tidak terlihat jelas');

  // Re-upload clears rejection reason, then admin confirms paid
  const reupload = await fetch(`${base}/plus/order/${created.id}/proof`, {
    method: 'POST',
    headers: { Authorization: 'Bearer buyer1', 'Content-Type': 'image/jpeg' },
    body: fakeJpeg
  });
  assert.equal(reupload.status, 200);
  assert.equal((await reupload.json()).proofRejectedReason, undefined);

  const confirm = await fetch(`${base}/admin/plus/order/${created.id}/confirm`, {
    method: 'POST',
    headers: { Authorization: 'Bearer admin', 'Content-Type': 'application/json' },
    body: '{}'
  });
  assert.equal(confirm.status, 200);
  assert.equal((await confirm.json()).status, 'paid');

  // Admin stays blocked from member checkout routes, while unknown routes return 404 (not misleading 403)
  const adminOrder = await fetch(`${base}/plus/order`, {
    method: 'POST',
    headers: { Authorization: 'Bearer admin', 'Content-Type': 'application/json' },
    body: JSON.stringify({ expectedPrice: 2000 })
  });
  assert.equal(adminOrder.status, 403);
  const unknownRoute = await fetch(`${base}/admin/unknown-route`, {
    method: 'POST',
    headers: { Authorization: 'Bearer admin', 'Content-Type': 'application/json' },
    body: '{}'
  });
  assert.equal(unknownRoute.status, 404);
});

class MemoryDb {
  values = new Map();

  collection(name) {
    const prefix = name + '/';
    const db = this;
    const query = (filters = []) => ({
      where: (field, comparator, value) => query([...filters, [field, comparator, value]]),
      orderBy: () => query(filters),
      limit: () => query(filters),
      get: async () => ({
        docs: [...db.values.entries()].filter(([key, doc]) => key.startsWith(prefix) && filters.every(
          ([field, comparator, value]) => comparator === '==' ? doc[field] === value : doc[field] > value
        )).map(([key]) => db.collection(name).doc(key.slice(prefix.length)).getSync())
      })
    });
    return {
      ...query(),
      doc(id) {
        const key = prefix + id;
        const ref = {
          id, key,
          getSync() {
            const record = db.values.get(key);
            return { ref, id, exists: Boolean(record), data: () => record, get: field => record?.[field] };
          },
          get: async () => ref.getSync(),
          set: async data => db.values.set(key, { ...data }),
          update: async data => db.values.set(key, { ...db.values.get(key), ...data })
        };
        return ref;
      }
    };
  }

  async runTransaction(body) {
    const writes = [];
    const write = (ref, value, merge) => writes.push(() =>
      this.values.set(ref.key, { ...(merge && this.values.get(ref.key)), ...value }));
    const result = await body({
      get: async target => {
        assert.equal(writes.length, 0, 'Firestore reads must precede writes');
        return target.get();
      },
      set: (ref, data, options) => write(ref, data, options?.merge),
      update: (ref, data) => write(ref, data, true),
      create: (ref, data) => write(ref, data, false)
    });
    writes.forEach(commit => commit());
    return result;
  }
}
