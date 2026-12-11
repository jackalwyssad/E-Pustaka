// Layanan inti pembayaran QRIS dan langganan E-Pustaka Plus (konektor Midtrans sandbox, order, rekonsiliasi, konfirmasi manual, dan bukti bayar).
// Dipakai oleh apiqris.js, index.js, http-api.js, reader.js, dan reports.js, serta memakai aturan periode dari domain.js.
import { createHash, randomUUID, timingSafeEqual } from 'node:crypto';
import { MAX_QRIS_TOTAL, MIN_PLUS_PRICE, PRICE, creditPeriods, paymentStatus } from './domain.js';

const BASE = 'https://api.sandbox.midtrans.com';
const OPEN = ['creating', 'pending', 'syncing'];
const QR_LIFETIME = 15 * 60_000;

// Adapter pembayaran QRIS khusus Midtrans sandbox (charge, cek status, normalisasi, dan verifikasi signature SHA-512).
export function sandboxPayments(db, key, request = fetch) {
  const enabled = process.env.ENABLE_QRIS_SANDBOX === 'true' && Boolean(key);

  async function midtrans(path, payload) {
    const response = await request(`${BASE}/v2/${path}`, {
      method: payload ? 'POST' : 'GET',
      headers: {
        Authorization: 'Basic ' + Buffer.from(key + ':').toString('base64'),
        Accept: 'application/json',
        ...(payload && { 'Content-Type': 'application/json' })
      },
      ...(payload && { body: JSON.stringify(payload) }),
      redirect: 'error',
      signal: AbortSignal.timeout(10_000)
    });
    const data = await response.json();
    if (response.status >= 500 || Number(data.status_code) >= 500) throw new Error('Provider unavailable');
    return data;
  }

  return paymentService(db, {
    name: 'midtrans', mode: 'sandbox', enabled, checkout: enabled,
    create: order => midtrans('charge', {
      payment_type: 'qris',
      qris: { acquirer: 'gopay' },
      transaction_details: { order_id: order.id, gross_amount: order.amount },
      item_details: [{ id: 'plus30', name: 'E-Pustaka Plus 30 hari', price: order.amount, quantity: 1 }],
      custom_expiry: { expiry_duration: 15, unit: 'minute' }
    }),
    lookup: async id => {
      const data = await midtrans(`${id}/status`);
      return String(data.status_code) === '404' ? null : data;
    },
    normalize(source, order) {
      const status = paymentStatus(source, order.id, order.amount);
      const providerId = source.transaction_id;
      const actionUrl = source.actions?.find(action => action.name === 'generate-qr-code')?.url;
      const qrUrl = typeof actionUrl === 'string' && actionUrl.startsWith(BASE + '/v2/qris/') ? actionUrl :
        /^[\da-f-]{36}$/i.test(providerId) ? `${BASE}/v2/qris/${providerId}/qr-code` : undefined;
      return {
        status, providerId, totalAmount: order.amount, qrUrl,
        paidAt: serviceTime(source.settlement_time || source.transaction_time),
        refundAmount: source.transaction_status === 'refund' ? order.amount : Number(source.refund_amount || 0),
        refundedAt: serviceTime(source.refund_time)
      };
    },
    authentic(payload) {
      const signature = payload.signature_key;
      if (typeof signature !== 'string' || !/^[0-9a-f]{128}$/i.test(signature)) return false;
      const expected = createHash('sha512')
        .update(payload.order_id + String(payload.status_code) + String(payload.gross_amount) + key).digest();
      return timingSafeEqual(Buffer.from(signature, 'hex'), expected);
    }
  });
}

// Mesin layanan langganan Plus berbasis Firestore yang bisa dipasangkan ke provider Midtrans maupun APIQris.
export function paymentService(db, provider, defaultPrice = PRICE) {
  const { name, mode, checkout } = provider;
  const orders = db.collection('paymentOrders');
  const orderScope = () => orders.where('mode', '==', mode);
  const members = db.collection(membershipCollection(mode));
  const customers = db.collection('paymentCustomers');
  const settings = () => db.collection('paymentSettings').doc(mode);
  const maximum = provider.maxPrice ?? MAX_QRIS_TOTAL;
  const priceFrom = snapshot => snapshot.get('price') ?? defaultPrice;
  const isValidPrice = price => Number.isSafeInteger(price) && price >= MIN_PLUS_PRICE && price <= maximum;
  const priceDetails = price => ({ price, minimum: MIN_PLUS_PRICE, maximum, mode });
  const customerId = uid => name === 'midtrans' ? uid : `${name}-${mode}-${uid}`;
  const belongs = order => order.mode === mode && (order.provider || 'midtrans') === name;

  async function pricing() {
    return priceDetails(priceFrom(await settings().get()));
  }

  async function setPrice(price, adminUid) {
    if (!isValidPrice(price)) {
      throw Object.assign(new Error('Masukkan harga dalam rupiah utuh sesuai rentang yang ditampilkan.'), { status: 400 });
    }
    await settings().set({ price, updatedBy: adminUid, updatedAt: Date.now() });
    return priceDetails(price);
  }

  // Ambil ringkasan status Plus pengguna, tagihan QRIS aktif (jika ada), dan 20 riwayat transaksi terakhir.
  async function state(uid) {
    const [membership, customer, history, setting] = await Promise.all([
      members.doc(uid).get(),
      customers.doc(customerId(uid)).get(),
      orderScope().where('uid', '==', uid).orderBy('createdAt', 'desc').limit(20).get(),
      settings().get()
    ]);
    const latest = customer.get('openOrder');
    const current = latest ? (await orders.doc(latest).get()).data() : null;
    const price = priceFrom(setting);
    return {
      endsAt: membership.get('endsAt') || 0,
      serverNow: Date.now(),
      checkoutEnabled: checkout && isValidPrice(price),
      mode,
      price,
      current: current && belongs(current) && OPEN.includes(current.status) ? publicOrder(current) : null,
      history: history.docs.map(doc => publicOrder(doc.data()))
    };
  }

  // Buat pesanan QRIS baru secara atomik atau pakai ulang order pending yang belum kedaluwarsa untuk mencegah tagihan ganda.
  async function create(uid, expectedPrice) {
    if (!checkout) return null;
    const customerRef = customers.doc(customerId(uid));
    const { order, provision } = await db.runTransaction(async tx => {
      const customer = await tx.get(customerRef);
      const current = customer.get('openOrder');
      const existing = current ? await tx.get(orders.doc(current)) : null;
      const setting = await tx.get(settings());
      const now = Date.now();
      const existingOpen = existing?.exists && belongs(existing.data()) && OPEN.includes(existing.get('status'));
      if (existingOpen && (existing.get('expiresAt') || 0) > now) {
        const claim = !existing.get('qrUrl') && (existing.get('createAfter') || 0) <= now;
        if (claim) tx.update(existing.ref, { createAfter: now + 20_000 });
        return { order: existing.data(), provision: claim };
      }
      const price = priceFrom(setting);
      if (!isValidPrice(price)) {
        throw Object.assign(new Error('Harga Plus belum tersedia untuk checkout.'), { status: 503 });
      }
      if (expectedPrice !== undefined && price !== expectedPrice) {
        throw Object.assign(new Error('Harga Plus baru saja berubah. Muat ulang untuk melihat harga terbaru.'), { status: 409 });
      }
      if (existingOpen) {
        tx.update(existing.ref, { status: 'expired', checkedAt: now });
      }
      const id = 'ep-' + randomUUID();
      const order = {
        id, uid, mode, provider: name, amount: price, status: 'creating',
        createdAt: now, expiresAt: now + QR_LIFETIME, createAfter: now + 20_000, nextCheckAt: now
      };
      tx.create(orders.doc(id), order);
      tx.set(customerRef, { openOrder: id }, { merge: true });
      return { order, provision: true };
    });
    if (provision) {
      try {
        const charge = await provider.create(order);
        if (charge && provider.normalize(charge, order).status === 'pending') {
          await applyStatus(orders.doc(order.id), charge);
        }
        await reconcile(order.id, uid, true);
      } catch {
        // ID pesanan yang sama dipakai ulang saat coba lagi jika provider sebenarnya sudah sempat menerima tagihan sebelum timeout.
      }
    } else if (order.expiresAt <= Date.now()) {
      await reconcile(order.id, uid);
    }
    return publicOrder((await orders.doc(order.id).get()).data());
  }

  // Cek status pesanan langsung ke provider dengan cooldown (1 detik untuk cek manual, 3 detik untuk polling biasa).
  async function reconcile(id, uid, force = false, manual = false) {
    if (!provider.enabled || !/^ep-[\da-f-]{36}$/.test(id)) return null;
    const ref = orders.doc(id);
    const reserved = await db.runTransaction(async tx => {
      const latest = await tx.get(ref);
      if (!latest.exists || !belongs(latest.data()) || (uid && latest.get('uid') !== uid)) return null;
      const data = latest.data();
      if (!force && !OPEN.includes(data.status)) {
        return { query: false, data };
      }
      const now = Date.now();
      const cooldown = manual ? 1_000 : 3_000;
      const minNext = manual ? (data.checkedAt || 0) + 1_000 : (data.nextCheckAt || 0);
      if (force || minNext <= now) {
        tx.update(ref, { nextCheckAt: now + cooldown });
        return { query: true, data };
      }
      return { query: false, data };
    });
    if (!reserved?.query) return publicOrder(reserved?.data);
    try {
      const source = await provider.lookup(id);
      if (!source) {
        if (reserved.data.expiresAt <= Date.now() && !reserved.data.providerId) {
          await db.runTransaction(async tx => {
            const fresh = await tx.get(ref);
            if (!fresh.get('providerId') && OPEN.includes(fresh.get('status'))) {
              tx.update(ref, { status: 'expired', checkedAt: Date.now() });
            }
          });
        }
      } else {
        await applyStatus(ref, source);
      }
    } catch (error) {
      if (force) throw error;
    }
    return publicOrder((await ref.get()).data());
  }

  // Terapkan status hasil provider ke Firestore secara atomik, cegah duplikasi referensi transaksi, dan hitung ulang masa aktif Plus.
  async function applyStatus(orderRef, source) {
    await db.runTransaction(async tx => {
      const snapshot = await tx.get(orderRef);
      const order = snapshot.data();
      if (!order || !belongs(order)) return;
      const checked = provider.normalize(source, order);
      const { status, providerId } = checked;
      const now = Date.now();
      if (status === 'syncing' || (order.providerId && order.providerId !== providerId)) {
        tx.update(orderRef, { ...(!order.activatedAt && { status: 'syncing' }), checkedAt: now });
        return;
      }
      if (order.activatedAt && status !== 'paid' && status !== 'refunded') return;
      if (order.status === 'refunded' && status !== 'refunded') return;
      if (order.status === 'expired' && status === 'pending') return;
      const identity = name === 'midtrans' ? providerId : `${name}/${mode}/${providerId}`;
      const paymentId = db.collection('providerTransactions').doc(createHash('sha256').update(identity).digest('hex'));
      const assignment = await tx.get(paymentId);
      if (assignment.exists && assignment.get('orderId') !== orderRef.id) {
        if (!order.activatedAt) tx.update(orderRef, { status: 'syncing', checkedAt: now });
        return;
      }
      const customerRef = customers.doc(customerId(order.uid));
      const customer = await tx.get(customerRef);
      const memberRef = members.doc(order.uid);
      const updates = { status, providerId, checkedAt: now };
      if (Number.isSafeInteger(checked.totalAmount)) updates.totalAmount = checked.totalAmount;
      if (checked.expiresAt) updates.expiresAt = checked.expiresAt;
      if (status === 'pending' && checked.qrUrl && !order.qrUrl) updates.qrUrl = checked.qrUrl;
      if (status === 'paid' || status === 'refunded') {
        const history = await tx.get(orderScope().where('uid', '==', order.uid).where('activatedAt', '>', 0));
        const assessedRefund = status === 'refunded' ? checked.refundAmount : 0;
        const refund = Math.min(checked.totalAmount, Math.max(order.refundedAmount || 0, assessedRefund || 0));
        const activatedAt = order.activatedAt || (status === 'paid' ? now : 0);
        const paidAt = order.paidAt || checked.paidAt || now;
        const previous = history.docs.filter(entry => entry.id !== orderRef.id);
        const periods = creditPeriods([
          ...previous.map(entry => entry.data()),
          { id: orderRef.id, activatedAt, refundedAmount: refund, totalAmount: checked.totalAmount }
        ]);
        const firstPurchase = order.firstPurchase ?? !previous.some(entry => entry.get('activatedAt') <= activatedAt);
        Object.assign(updates, {
          activatedAt, paidAt, refundedAmount: refund, firstPurchase,
          ...(refund > (order.refundedAmount || 0) && { refundedAt: checked.refundedAt || now })
        });
        tx.set(memberRef, { ...periods, updatedAt: now });
        if (refund > (order.refundedAmount || 0)) {
          tx.create(db.collection('paymentRefunds').doc(`${orderRef.id}-${refund}`), {
            orderId: orderRef.id, mode, amount: refund - (order.refundedAmount || 0),
            refundedAt: updates.refundedAt
          });
        }
      }
      if (!assignment.exists) tx.create(paymentId, { orderId: orderRef.id });
      tx.update(orderRef, updates);
      if (!OPEN.includes(status) && customer.get('openOrder') === orderRef.id) {
        tx.update(customerRef, { openOrder: null });
      }
    });
  }

  // Terima notifikasi webhook dari provider, pastikan signature valid, lalu paksa rekonsiliasi order terkait.
  async function webhook(payload, headers = {}) {
    if (!payload || !provider.authentic(payload, headers)) return false;
    // APIQris mengirim ping bertanda tangan dari dashboard sebelum checkout diaktifkan.
    if (name === 'apiqris' && payload.event === 'ping') return true;
    if (!provider.enabled) return false;
    const orderId = name === 'apiqris'
      ? payload.data?.ref_id ?? payload.data?.order_id ?? payload.ref_id ?? payload.order_id
      : payload.order_id;
    if (typeof orderId === 'string') await reconcile(orderId, null, true);
    return true;
  }

  // Sapu hingga 40 order terbuka yang waktunya dicek ulang (dijalankan cron 5 menit per batch 5 order).
  async function refreshPending() {
    if (!provider.enabled) return;
    let query = orderScope().where('status', 'in', OPEN);
    if (name !== 'midtrans') query = query.where('provider', '==', name);
    const pending = await query
      .where('nextCheckAt', '<=', Date.now()).orderBy('nextCheckAt').limit(40).get();
    for (let i = 0; i < pending.size; i += 5) {
      await Promise.all(pending.docs.slice(i, i + 5).map(doc => reconcile(doc.id, null)));
    }
  }

  // Konfirmasi pembayaran secara manual oleh admin, aktifkan/perpanjang masa Plus 30 hari, dan tutup openOrder pengguna.
  async function confirmManual(id, adminUid) {
    if (!/^ep-[\da-f-]{36}$/.test(id || '')) return null;
    const orderRef = orders.doc(id);
    const updated = await db.runTransaction(async tx => {
      const snapshot = await tx.get(orderRef);
      const order = snapshot.data();
      if (!order || !belongs(order)) return null;
      if (order.status === 'refunded') {
        throw Object.assign(new Error('Pesanan yang sudah direfund tidak dapat dikonfirmasi ulang.'), { status: 409 });
      }
      if (order.status === 'paid' && order.activatedAt > 0) {
        return order;
      }
      const now = Date.now();
      const customerRef = customers.doc(customerId(order.uid));
      const memberRef = members.doc(order.uid);
      const identity = order.providerId
        ? (name === 'midtrans' ? order.providerId : `${name}/${mode}/${order.providerId}`)
        : null;
      const paymentRef = identity
        ? db.collection('providerTransactions').doc(createHash('sha256').update(identity).digest('hex'))
        : null;

      const [customer, history, assignment] = await Promise.all([
        tx.get(customerRef),
        tx.get(orderScope().where('uid', '==', order.uid).where('activatedAt', '>', 0)),
        paymentRef ? tx.get(paymentRef) : Promise.resolve(null)
      ]);
      if (assignment?.exists && assignment.get('orderId') !== orderRef.id) {
        throw Object.assign(new Error('Referensi pembayaran ini sudah terhubung ke pesanan lain.'), { status: 409 });
      }

      const totalAmount = Number.isSafeInteger(order.totalAmount) ? order.totalAmount : order.amount;
      const activatedAt = order.activatedAt || now;
      const paidAt = order.paidAt || now;
      const previous = history.docs.filter(entry => entry.id !== orderRef.id);
      const periods = creditPeriods([
        ...previous.map(entry => entry.data()),
        { id: orderRef.id, activatedAt, refundedAmount: 0, totalAmount }
      ]);
      const firstPurchase = order.firstPurchase ?? !previous.some(entry => entry.get('activatedAt') <= activatedAt);
      const updates = {
        status: 'paid',
        totalAmount,
        activatedAt,
        paidAt,
        refundedAmount: 0,
        firstPurchase,
        checkedAt: now,
        confirmedManually: true,
        confirmedBy: adminUid,
        proofRejectedReason: null
      };
      tx.set(memberRef, { ...periods, updatedAt: now });
      if (paymentRef && !assignment?.exists) tx.create(paymentRef, { orderId: orderRef.id });
      tx.update(orderRef, updates);
      if (customer.get('openOrder') === orderRef.id) {
        tx.update(customerRef, { openOrder: null });
      }
      return { ...order, ...updates };
    });
    return publicOrder(updated);
  }

  // Validasi header JPEG (maks 5 MB), simpan foto bukti pembayaran ke storage privat, dan catat metadatanya di pesanan.
  async function submitProof(id, uid, jpegBuffer, note, saveProof) {
    if (!/^ep-[\da-f-]{36}$/.test(id || '')) return null;
    if (!Buffer.isBuffer(jpegBuffer) || jpegBuffer.length === 0) {
      throw Object.assign(new Error('Foto bukti pembayaran kosong.'), { status: 400 });
    }
    if (jpegBuffer.length > 5 * 1024 * 1024) {
      throw Object.assign(new Error('Ukuran foto bukti maksimal 5 MB.'), { status: 413 });
    }
    if (jpegBuffer.length < 4 || jpegBuffer[0] !== 0xff || jpegBuffer[1] !== 0xd8) {
      throw Object.assign(new Error('Format foto bukti harus JPEG.'), { status: 400 });
    }
    const orderRef = orders.doc(id);
    const snap = await orderRef.get();
    const order = snap.data();
    if (!order || !belongs(order) || order.uid !== uid) return null;
    if (order.status === 'paid') {
      throw Object.assign(new Error('Pesanan ini sudah lunas.'), { status: 409 });
    }
    if (order.status === 'refunded') {
      throw Object.assign(new Error('Pesanan ini sudah direfund.'), { status: 409 });
    }
    const proofKey = `proofs/${id}/${randomUUID()}.jpg`;
    await saveProof(proofKey, jpegBuffer);
    const now = Date.now();
    const cleanNote = String(note || '').trim().slice(0, 240);
    const updates = {
      proofKey,
      proofUploadedAt: now,
      proofNote: cleanNote,
      proofRejectedReason: null,
      proofRejectedAt: null
    };
    await orderRef.update(updates);
    return publicOrder({ ...order, ...updates });
  }

  async function getProofKey(id) {
    if (!/^ep-[\da-f-]{36}$/.test(id || '')) return null;
    const snap = await orders.doc(id).get();
    const order = snap.data();
    if (!order || !belongs(order) || !order.proofKey) return null;
    return order.proofKey;
  }

  // Catat alasan penolakan bukti pembayaran oleh admin agar anggota diminta mengunggah ulang foto yang sesuai.
  async function rejectProof(id, adminUid, reason = '') {
    if (!/^ep-[\da-f-]{36}$/.test(id || '')) return null;
    const orderRef = orders.doc(id);
    const snap = await orderRef.get();
    const order = snap.data();
    if (!order || !belongs(order)) return null;
    if (order.status === 'paid' || order.status === 'refunded') {
      throw Object.assign(new Error('Pesanan yang sudah selesai tidak dapat ditolak buktinya.'), { status: 409 });
    }
    const cleanReason = String(reason || '').trim().slice(0, 240) ||
      'Bukti pembayaran belum sesuai. Mohon periksa kembali dan unggah ulang.';
    const updates = {
      proofRejectedReason: cleanReason,
      proofRejectedAt: Date.now(),
      proofRejectedBy: adminUid
    };
    await orderRef.update(updates);
    return publicOrder({ ...order, ...updates });
  }

  return {
    create, state, pricing, setPrice, reconcile, confirmManual,
    submitProof, getProofKey, rejectProof, webhook, refreshPending, mode
  };
}

export function membershipCollection(mode) {
  return mode === 'live' ? 'liveMemberships' : 'memberships';
}

function serviceTime(value) {
  return typeof value === 'string' ? Date.parse(value.replace(' ', 'T') + '+07:00') : 0;
}

// Saring field pesanan yang aman dikirim ke klien (tautan QR hanya tampil selama status pending dan belum kedaluwarsa).
function publicOrder(order) {
  if (!order) return null;
  const {
    id, status, amount, totalAmount, qrUrl, providerId, createdAt, expiresAt,
    paidAt, activatedAt, mode, provider, proofUploadedAt, proofNote,
    proofRejectedReason, confirmedManually
  } = order;
  return {
    id, status, amount, totalAmount: totalAmount ?? amount, createdAt, expiresAt, mode,
    provider: provider || 'midtrans',
    ...(providerId && { providerId }),
    ...(qrUrl && status === 'pending' && expiresAt > Date.now() && { qrUrl }),
    ...(paidAt && { paidAt }),
    ...(activatedAt && { activatedAt }),
    ...(proofUploadedAt && { proofUploadedAt }),
    ...(proofNote && { proofNote }),
    ...(proofRejectedReason && { proofRejectedReason }),
    ...(confirmedManually && { confirmedManually: true })
  };
}
