// Router HTTP utama backend E-Pustaka untuk webhook QRIS, upload PDF/bukti bayar, reader, pinjaman, Plus, dan laporan.
// Dipakai bersama oleh index.js (Cloud Functions) dan local-server.js (Express), lalu meneruskan ke reports.js, reader.js, library.js, payments.js, dan publish.js.
import { pipeline } from 'node:stream/promises';
import { catalogStock, editCategory, saveCatalogBook } from './catalog.js';
import { changeRole } from './user-role.js';
import { adminReport } from './reports.js';
import { readerRequest } from './reader.js';
import { demoFor, loadDemo, saveDemo } from './loan-demo.js';
import { registerDevice } from './library-push.js';
import { libraryAction } from './library.js';

const PROMO_VERSION = 2;

// Susun middleware/handler HTTP tunggal yang memverifikasi token Firebase dan memetakan setiap rute API.
export function createApiHandler({
  db, auth, verifyIdToken, openPage, createPayments, webhookPath, publishBook, saveProof, openProof
}) {
  return async (req, res) => {
    res.set('Cache-Control', 'no-store');
    res.set('X-Content-Type-Options', 'nosniff');
    try {
      const payments = createPayments();
      const path = req.path.replace(/\/$/, '');
      // Endpoint webhook pembayaran (tanpa auth user, verifikasi lewat signature provider)
      if (req.method === 'POST' && path === webhookPath) {
        const valid = await payments.webhook(req.body, {
          raw: req.rawBody, signature: req.get('X-APIQris-Signature')
        });
        return res.sendStatus(valid ? 200 : 401);
      }
      const user = await identify(req, verifyIdToken);
      // Upload berkas PDF buku oleh admin untuk dirender menjadi halaman gambar privat
      const pdfBookId = /^\/admin\/books\/([\w-]{1,120})\/pdf$/.exec(path)?.[1];
      if (pdfBookId && req.method === 'POST' && req.is('application/pdf')) {
        if (!user) return res.status(401).json({ message: 'Silakan masuk kembali.' });
        if (user.admin !== true) return res.status(403).json({ message: 'Upload PDF hanya tersedia untuk admin.' });
        if (!publishBook) return res.status(503).json({ message: 'Layanan penerbitan PDF belum aktif di server.' });
        const pdfBuffer = Buffer.isBuffer(req.body) ? req.body : req.rawBody;
        return res.json(await publishBook(pdfBookId, pdfBuffer));
      }
      // Upload foto bukti transfer JPEG oleh anggota untuk pesanan QRIS yang belum lunas
      const proofUploadOrderId = /^\/plus\/order\/(ep-[\da-f-]{36})\/proof$/.exec(path)?.[1];
      if (proofUploadOrderId && req.method === 'POST' && req.is('image/jpeg')) {
        if (!user) return res.status(401).json({ message: 'Silakan masuk kembali.' });
        if (user.admin === true) return res.sendStatus(403);
        if (!saveProof) return res.status(503).json({ message: 'Layanan bukti pembayaran belum aktif.' });
        const jpegBuffer = Buffer.isBuffer(req.body) ? req.body : req.rawBody;
        const note = decodeProofNote(req.get('X-Proof-Note'));
        const updated = await payments.submitProof(proofUploadOrderId, user.uid, jpegBuffer, note, saveProof);
        return updated ? res.json(updated) : res.status(404).json({ message: 'Pesanan tidak ditemukan.' });
      }
      // Rute lainnya hanya menerima GET atau POST berformat application/json
      const limited = req.method === 'GET' || (req.method === 'POST' && req.is('application/json'));
      if (!limited) return res.sendStatus(405);
      if (path.startsWith('/reader/')) {
        return await readerRequest(db, openPage, req, res, path, user, payments.mode);
      }
      if (!user) return res.status(401).json({ message: 'Silakan masuk kembali.' });
      // Rute khusus admin: pengaturan harga Plus, konfirmasi manual, penolakan bukti, lihat foto bukti, dan laporan
      const stockId = /^\/admin\/catalog\/stock\/([\w-]{1,120})$/.exec(path)?.[1];
      if (stockId && req.method === 'GET') {
        if (user.admin !== true) return res.sendStatus(403);
        return res.json(await catalogStock(db, stockId));
      }
      if (req.method === 'POST' && ['/admin/catalog/book', '/admin/catalog/category', '/admin/users/role'].includes(path)) {
        if (user.admin !== true) return res.sendStatus(403);
        if (path === '/admin/users/role') return res.json(await changeRole(db, auth, user, req.body));
        return res.json(await (path === '/admin/catalog/book' ? saveCatalogBook : editCategory)(db, req.body));
      }
      if (path === '/admin/library/demo') {
        if (user.admin !== true) return res.sendStatus(403);
        return res.json(req.method === 'POST'
          ? await saveDemo(db, user.uid, req.body)
          : await loadDemo(db));
      }
      if (path === '/library/durations' && req.method === 'GET') {
        const demo = demoFor(await loadDemo(db), user.uid);
        return res.json({ demo: Boolean(demo), ...demo });
      }
      if (path === '/admin/plus/price') {
        if (user.admin !== true) return res.status(403).json({ message: 'Harga Plus hanya dapat diubah oleh admin.' });
        return res.json(req.method === 'POST'
          ? await payments.setPrice(req.body?.price, user.uid)
          : await payments.pricing());
      }
      const confirmOrderId = /^\/admin\/plus\/order\/(ep-[\da-f-]{36})\/confirm$/.exec(path)?.[1];
      if (confirmOrderId && req.method === 'POST') {
        if (user.admin !== true) return res.status(403).json({ message: 'Konfirmasi pembayaran hanya tersedia untuk admin.' });
        const confirmed = await payments.confirmManual(confirmOrderId, user.uid);
        return confirmed ? res.json(confirmed) : res.status(404).json({ message: 'Pesanan tidak ditemukan.' });
      }
      const rejectProofOrderId = /^\/admin\/plus\/order\/(ep-[\da-f-]{36})\/reject-proof$/.exec(path)?.[1];
      if (rejectProofOrderId && req.method === 'POST') {
        if (user.admin !== true) return res.status(403).json({ message: 'Konfirmasi pembayaran hanya tersedia untuk admin.' });
        const rejected = await payments.rejectProof(rejectProofOrderId, user.uid, req.body?.reason);
        return rejected ? res.json(rejected) : res.status(404).json({ message: 'Pesanan tidak ditemukan.' });
      }
      const viewProofOrderId = /^\/admin\/plus\/order\/(ep-[\da-f-]{36})\/proof$/.exec(path)?.[1];
      if (viewProofOrderId && req.method === 'GET') {
        if (user.admin !== true) return res.status(403).json({ message: 'Bukti pembayaran hanya tersedia untuk admin.' });
        if (!openProof) return res.status(503).json({ message: 'Layanan bukti pembayaran belum aktif.' });
        const proofKey = await payments.getProofKey(viewProofOrderId);
        if (!proofKey) return res.status(404).json({ message: 'Bukti pembayaran belum diunggah.' });
        const streamFactory = await openProof(proofKey);
        if (!streamFactory) return res.status(404).json({ message: 'Bukti pembayaran tidak ditemukan.' });
        res.type('image/jpeg');
        await pipeline(streamFactory(), res);
        return;
      }
      if (path === '/reports' && req.method === 'GET') {
        if (user.admin !== true) return res.status(403).json({ message: 'Laporan hanya tersedia untuk admin.' });
        return res.json(await adminReport(db, req.query, Date.now(), payments.mode));
      }
      // Aksi peminjaman/antrean, status langganan Plus, dan pengecekan pop-up promo Plus
      if (path === '/library/device' && req.method === 'POST') {
        return res.json(await registerDevice(db, user.uid, req.body));
      }
      if (path === '/library/action' && req.method === 'POST') {
        return res.json(await libraryAction(db, user, req.body));
      }
      if (path === '/plus' && req.method === 'GET') {
        return res.json({ ...await payments.state(user.uid), admin: user.admin === true });
      }
      if (path === '/plus/promo') {
        if (user.admin === true) return res.json({ show: false });
        const displayed = req.method === 'POST' && req.body?.displayed === true;
        const state = displayed ? null : await payments.state(user.uid);
        if (state && (!state.checkoutEnabled || state.endsAt > Date.now())) {
          return res.json({ show: false });
        }
        const ref = db.collection('plusPromos').doc(user.uid);
        if (req.method === 'GET') {
          const previous = await ref.get();
          return res.json({ show: (previous.get('version') || 0) < PROMO_VERSION, price: state.price });
        }
        // APK versi lama masih mencatat penayangan promo pertama lewat POST tanpa flag displayed.
        const version = displayed ? PROMO_VERSION : 1;
        const show = await db.runTransaction(async tx => {
          const promo = await tx.get(ref);
          if (promo.get('version') >= version) return false;
          tx.set(ref, { version, seenAt: Date.now() });
          return true;
        });
        return res.json(displayed ? { show: false } : { show, price: state.price });
      }
      // Endpoint checkout dan cek status order QRIS (khusus akun non-admin)
      if (path === '/plus/order' && req.method === 'POST') {
        if (user.admin === true) return res.sendStatus(403);
        const order = await payments.create(user.uid, req.body?.expectedPrice);
        return order ? res.json(order) : res.status(503).json({ message: 'Pembayaran QRIS belum aktif.' });
      }
      const orderId = /^\/plus\/order\/(ep-[\da-f-]{36})$/.exec(path)?.[1];
      if (orderId && req.method === 'GET') {
        if (user.admin === true) return res.sendStatus(403);
        const order = await payments.reconcile(orderId, user.uid, false, req.query.manual === '1');
        return order ? res.json(order) : res.sendStatus(404);
      }
      return res.sendStatus(404);
    } catch (error) {
      if (res.headersSent || res.destroyed) return;
      if (error.code?.startsWith?.('auth/')) return res.sendStatus(401);
      if (Number.isInteger(error.status) && error.status >= 400 && error.status < 600) {
        return res.status(error.status).json({ message: error.message });
      }
      if (/^(Tanggal|Pilih rentang|Jenis laporan|Data terlalu banyak)/.test(error.message)) {
        return res.status(400).json({ message: error.message });
      }
      console.error('E-Pustaka request failed', { path: req.path, code: error.code, message: error.message });
      return res.status(503).json({ message: 'Layanan sementara tidak tersedia. Coba lagi.' });
    }
  };
}

// Ambil dan verifikasi Bearer ID token Firebase dari header Authorization.
async function identify(req, verifyIdToken) {
  const header = req.get('Authorization');
  if (!header) return null;
  const token = /^Bearer ([\w.-]+)$/.exec(header)?.[1];
  if (!token) throw Object.assign(new Error('Token tidak valid.'), { status: 401 });
  return verifyIdToken(token);
}

// Decode header X-Proof-Note (URL-encoded) dengan fallback teks asli jika gagal decode.
function decodeProofNote(headerValue) {
  if (!headerValue) return '';
  try {
    return decodeURIComponent(headerValue);
  } catch {
    return String(headerValue);
  }
}
