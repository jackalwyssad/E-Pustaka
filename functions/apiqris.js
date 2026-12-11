// Konektor pembayaran QRIS via APIQris (pembuatan invoice, cek status, normalisasi respons, dan verifikasi webhook).
// Dipakai oleh index.js dan local-server.js, serta memanfaatkan batas harga dari domain.js dan mesin transaksi di payments.js.
import { createHmac, timingSafeEqual } from 'node:crypto';
import { MAX_QRIS_TOTAL, MIN_PLUS_PRICE, PRICE } from './domain.js';
import { paymentService } from './payments.js';

const HOST = 'https://app.apiqris.com';

// Susun paymentService berbasis APIQris dari variabel lingkungan (mode live/sandbox, harga dasar, dan opsi kode unik).
export function configuredApiQris(db, key, secret, env = process.env, request = fetch) {
  const mode = env.APIQRIS_MODE === 'live' ? 'live' : 'sandbox';
  const price = env.APIQRIS_PLUS_PRICE ? Number(env.APIQRIS_PLUS_PRICE) : PRICE;
  if (!Number.isSafeInteger(price) || price < MIN_PLUS_PRICE || price > MAX_QRIS_TOTAL) {
    throw new Error('APIQRIS_PLUS_PRICE di luar batas nominal QRIS.');
  }
  return paymentService(db, apiqrisConnector({
    mode, key, secret, checkout: env.ENABLE_APIQRIS_CHECKOUT === 'true',
    maxDifference: env.APIQRIS_MAX_PRICE_DIFFERENCE ? Number(env.APIQRIS_MAX_PRICE_DIFFERENCE) : undefined,
    uniqueMode: env.APIQRIS_UNIQUE_MODE,
    accountId: env.APIQRIS_QRIS_ACCOUNT_ID, callbackUrl: env.APIQRIS_CALLBACK_URL, request
  }), price);
}

// Buat adapter provider APIQris yang kompatibel dengan antarmuka paymentService.
export function apiqrisConnector({
  key, secret, mode = 'sandbox', checkout = false, maxDifference = mode === 'sandbox' ? 999 : 0,
  uniqueMode, accountId, callbackUrl, request = fetch
}) {
  const prefix = mode === 'live' ? 'AQ_LIVE_' : 'AQ_TEST_';
  const enabled = key?.startsWith(prefix) === true && Boolean(secret);
  const differenceLimit = Number.isSafeInteger(maxDifference) && maxDifference >= 0 && maxDifference <= 999
    ? maxDifference : 0;
  const maxPrice = MAX_QRIS_TOTAL - (mode === 'sandbox' || uniqueMode === 'add' ? differenceLimit : 0);

  // Helper request HTTP ke REST API APIQris v1 dengan Bearer token dan timeout 10 detik.
  async function call(path, payload) {
    const response = await request(HOST + '/v1' + path, {
      method: payload ? 'POST' : 'GET',
      headers: {
        Authorization: 'Bearer ' + key,
        Accept: 'application/json',
        ...(payload && { 'Content-Type': 'application/json' })
      },
      ...(payload && { body: JSON.stringify(payload) }),
      redirect: 'error',
      signal: AbortSignal.timeout(10_000)
    });
    if (response.status === 404) return null;
    if (!response.ok) throw new Error(`APIQris request failed (${response.status})`);
    const payloadJson = await response.json();
    return payloadJson.data ?? payloadJson;
  }

  // Validasi dan petakan payload invoice APIQris ke format internal; kalau ada kejanggalan, kembalikan status syncing.
  function normalize(invoice, order) {
    const totalAmount = invoice.total_amount;
    const difference = invoice.unique_code;
    const providerId = invoice.id;
    const validId = typeof providerId === 'string' &&
      /^(?:qr_[\w-]{1,120}|[\da-f]{8}(?:-[\da-f]{4}){3}-[\da-f]{12})$/i.test(providerId);
    const reportedMode = invoice.mode === 'test' ? 'sandbox' : invoice.mode;
    if ((invoice.ref_id ?? invoice.order_id) !== order.id || !validId ||
        (reportedMode != null && mode !== reportedMode) ||
        invoice.amount !== order.amount || !Number.isSafeInteger(totalAmount) || totalAmount > MAX_QRIS_TOTAL ||
        !Number.isSafeInteger(difference) || totalAmount !== order.amount + difference) {
      return { status: 'syncing' };
    }
    const status = {
      pending: 'pending', paid: 'paid', expired: 'expired', cancelled: 'failed'
    }[invoice.status] || 'syncing';
    const expiresAt = Date.parse(invoice.expires_at);
    const allowedDirection = mode !== 'live' || (uniqueMode === 'add' ? difference >= 0 : difference <= 0);
    const allowed = order.totalAmount != null ? order.totalAmount === totalAmount :
      Math.abs(difference) <= differenceLimit && allowedDirection;
    if (!allowed) {
      return { status: ['expired', 'failed'].includes(status) ? status : 'syncing', providerId: invoice.id };
    }
    if (status === 'paid' && invoice.paid_amount != null && invoice.paid_amount !== totalAmount) {
      return { status: 'syncing' };
    }
    // Batasi URL gambar QR hanya dari host resmi APIQris agar tidak bisa disisipi tautan asing.
    const legacyQr = `${HOST}/v1/qr/${providerId}.png`;
    const publicQr = `${HOST}/api/public/invoices/${providerId}/qr.png`;
    const qrUrl = [legacyQr, publicQr].includes(invoice.qr_image_url) ? invoice.qr_image_url : undefined;
    return {
      status, providerId, totalAmount, qrUrl,
      ...(Number.isFinite(expiresAt) && { expiresAt }),
      paidAt: Date.parse(invoice.paid_at)
    };
  }

  return {
    name: 'apiqris', mode, enabled, checkout: enabled && checkout, normalize, maxPrice,
    create: order => call('/invoices', {
      amount: order.amount, order_id: order.id, expired_minutes: 15,
      ...(callbackUrl && { callback_url: callbackUrl }),
      ...(accountId && { qris_account_id: accountId })
    }),
    lookup: id => call('/invoices/' + encodeURIComponent(id)),
    authentic: (_payload, headers) => verifyApiQrisSignature(headers.signature, headers.raw, secret)
  };
}

// Verifikasi header X-APIQris-Signature memakai HMAC-SHA256 (t=<detik>, v1=<hex>) dengan batas selisih waktu 5 menit.
export function verifyApiQrisSignature(header, raw, secret, now = Math.floor(Date.now() / 1000)) {
  if (!Buffer.isBuffer(raw) || typeof header !== 'string' || !secret) return false;
  const signature = /^t=(\d{1,12}),\s*v1=([a-f0-9]{64})$/i.exec(header.trim());
  if (!signature || Math.abs(now - Number(signature[1])) > 300) return false;
  const expected = createHmac('sha256', secret).update(signature[1] + '.').update(raw).digest();
  return timingSafeEqual(expected, Buffer.from(signature[2], 'hex'));
}
