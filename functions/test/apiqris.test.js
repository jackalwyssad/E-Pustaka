import assert from 'node:assert/strict';
import { createHmac } from 'node:crypto';
import { test } from 'node:test';
import { apiqrisConnector, verifyApiQrisSignature } from '../apiqris.js';
import { paymentService } from '../payments.js';

test('APIQris accepts a configured discount adjustment and verifies the amount saved on the order', () => {
  const driver = apiqrisConnector({ mode: 'live', key: 'AQ_LIVE_testing', secret: 'test', maxDifference: 99 });
  const order = { id: 'ep-order', amount: 90_000 };
  const invoice = {
    id: 'qr_123', order_id: order.id, amount: 90_000, total_amount: 89_988,
    unique_code: -12, status: 'pending', expires_at: '2026-12-09T18:15:00+07:00',
    qr_image_url: 'https://app.apiqris.com/v1/qr/qr_123.png'
  };
  assert.equal(driver.normalize(invoice, order).totalAmount, 89_988);
  assert.equal(driver.normalize({ ...invoice, total_amount: 90_012, unique_code: 12 }, order).status, 'syncing');
  const expired = driver.normalize({ ...invoice, total_amount: 90_012, unique_code: 12, status: 'expired' }, order);
  assert.equal(expired.status, 'expired');
  assert.equal(expired.totalAmount, undefined);
  assert.equal(driver.normalize({ ...invoice, total_amount: 89_987 }, order).status, 'syncing');
  assert.equal(driver.normalize({ ...invoice, status: 'paid' }, { ...order, totalAmount: 89_989 }).status, 'syncing');
  assert.equal(driver.normalize({ ...invoice, order_id: 'other', status: 'paid' }, order).status, 'syncing');
  assert.equal(driver.normalize({ ...invoice, status: 'paid' }, { ...order, totalAmount: 89_988 }).status, 'paid');
});

test('APIQris signature covers the raw body and expires after five minutes', () => {
  const now = 1_800_000_000;
  const raw = Buffer.from('{ "event": "invoice.paid" }');
  const signature = createHmac('sha256', 'secret').update(`${now}.`).update(raw).digest('hex');
  const header = `t=${now},v1=${signature}`;
  assert.equal(verifyApiQrisSignature(header, raw, 'secret', now), true);
  assert.equal(verifyApiQrisSignature(header, Buffer.from('{"event":"invoice.paid"}'), 'secret', now), false);
  assert.equal(verifyApiQrisSignature(header, raw, 'secret', now + 301), false);
});

test('APIQris never enables live checkout using a test key', () => {
  const testKey = apiqrisConnector({ mode: 'live', key: 'AQ_TEST_example', secret: 'secret', checkout: true });
  assert.equal(testKey.enabled, false);
  assert.equal(testKey.checkout, false);
});

test('a signed APIQris dashboard ping works with checkout disabled and never processes a live invoice', async () => {
  const secret = 'test-webhook-secret';
  const provider = apiqrisConnector({ mode: 'sandbox', key: 'AQ_LIVE_example', secret });
  const db = { collection: () => ({ doc: () => assert.fail('The ping must not read an order') }) };
  const service = paymentService(db, provider);
  const send = (body, key = secret) => {
    const raw = Buffer.from(JSON.stringify(body));
    const now = Math.floor(Date.now() / 1000);
    const digest = createHmac('sha256', key).update(`${now}.`).update(raw).digest('hex');
    return service.webhook(body, { raw, signature: `t=${now},v1=${digest}` });
  };
  assert.equal(await send({ event: 'ping' }), true);
  assert.equal(await send({ event: 'ping' }, 'wrong'), false);
  assert.equal(await send({ event: 'invoice.paid', order_id: 'ep-00000000-0000-0000-0000-000000000001' }), false);
  assert.equal(await service.create('anyone'), null);
});
