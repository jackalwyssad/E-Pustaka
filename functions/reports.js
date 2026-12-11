// Penyusun data laporan admin untuk tab perpustakaan (library) dan langganan/pembayaran (plus).
// Dipanggil oleh GET /reports di http-api.js serta memakai rentang waktu WIB dari domain.js dan koleksi membership dari payments.js.
import { DAY, LOAN_OPEN, reportWindow } from './domain.js';
import { membershipCollection } from './payments.js';

const MAX_ROWS = 5000;

// Pilih jenis laporan (library atau plus) sesuai parameter query dan batas tanggal WIB.
export async function adminReport(db, request, now = Date.now(), mode = 'sandbox') {
  const window = reportWindow(request.start, request.end);
  switch (request.tab) {
    case 'library': return libraryReport(db, window, now);
    case 'plus': return plusReport(db, window, now, mode);
    default: throw new Error('Jenis laporan tidak valid.');
  }
}

// Kumpulkan metrik peminjaman, sesi kilat, pengembalian, antrean, pembaca Plus unik, dan rekap per judul buku.
async function libraryReport(db, { from, to }, now) {
  const loans = db.collection('loans');
  const queue = db.collection('queue');
  const [started, returned, active, overdue, waiting, reads] = await Promise.all([
    rows(inRange(loans, 'tanggalPinjam', from, to)),
    count(inRange(loans, 'tanggalKembali', from, to)),
    count(loans.where('status', 'in', LOAN_OPEN).where('tanggalJatuhTempo', '>', now)),
    count(loans.where('status', 'in', LOAN_OPEN).where('tanggalJatuhTempo', '>', 0).where('tanggalJatuhTempo', '<=', now)),
    count(queue.where('status', '==', 'menunggu')),
    rows(inRange(db.collection('readingEvents'), 'startedAt', from, to))
  ]);
  const titles = new Map();
  const plusTitles = new Map();
  let quick = 0;
  for (const doc of started) {
    const loan = doc.data();
    if (loan.tipe === 'kilat') quick++;
    addTitle(titles, loan.bookId, loan.judulBuku);
  }
  const readers = new Set();
  for (const doc of reads) {
    const read = doc.data();
    readers.add(read.uid);
    addTitle(plusTitles, read.bookId, read.title);
  }
  const columns = ['Buku', 'Aktivitas', 'Jumlah'];
  return {
    metrics: [
      metric('Pinjaman reguler', started.length - quick), metric('Sesi Kilat', quick),
      metric('Pengembalian', returned), metric('Pinjaman aktif saat ini', active),
      metric('Terlambat saat ini', overdue), metric('Antrean menunggu saat ini', waiting),
      metric('Pembaca Plus unik', readers.size)
    ],
    columns,
    rows: [...titleRows(titles, 'Peminjaman'), ...titleRows(plusTitles, 'Baca Plus')]
  };
}

// Kumpulkan metrik langganan Plus, omzet/refund, tabel pesanan QRIS, dan metadata bukti bayar untuk verifikasi admin.
async function plusReport(db, { from, to }, now, mode) {
  const orders = db.collection('paymentOrders').where('mode', '==', mode);
  const memberships = db.collection(membershipCollection(mode));
  const [created, paid, refund, active, ending] = await Promise.all([
    rows(inRange(orders, 'createdAt', from, to)),
    rows(inRange(orders, 'paidAt', from, to)),
    rows(inRange(db.collection('paymentRefunds').where('mode', '==', mode), 'refundedAt', from, to)),
    count(memberships.where('endsAt', '>', now)),
    count(memberships.where('endsAt', '>', now).where('endsAt', '<=', now + 7 * DAY))
  ]);
  const purchases = paid.map(doc => doc.data()).filter(order => order.activatedAt > 0 || order.status === 'refunded');
  const appOrders = new Map([...created, ...paid].map(doc => [doc.id, doc.data()]));
  const byStatus = status => created.filter(doc => status.includes(doc.get('status'))).length;
  const paidGross = purchases.reduce((total, order) => total + (order.totalAmount ?? order.amount), 0);
  const refunded = refund.reduce((total, event) => total + event.get('amount'), 0);
  const first = purchases.filter(order => order.firstPurchase === true).length;
  return {
    mode,
    metrics: [
      metric('Plus aktif saat ini', active), metric('Berakhir dalam 7 hari', ending),
      metric('Pembelian pertama', first), metric('Pembelian ulang', purchases.length - first),
      metric('Pembayaran terkonfirmasi', purchases.length),
      metric('Menunggu / sinkronisasi', byStatus(['creating', 'pending', 'syncing'])),
      metric('Kedaluwarsa / gagal', byStatus(['expired', 'failed'])),
      metric(mode === 'sandbox' ? 'Omzet simulasi' : 'Pembayaran terkonfirmasi (bruto)', paidGross, 'idr'),
      metric(mode === 'sandbox' ? 'Refund simulasi' : 'Refund', mode === 'sandbox' || refund.length > 0 ? refunded : null, 'idr'),
      metric('Biaya penyedia', null, 'idr'), metric('Dana bersih', null, 'idr'),
      metric('Dana cair', null, 'idr'), metric('Dana belum cair', null, 'idr')
    ],
    columns: ['Pesanan', 'Akun', 'Referensi penyedia', 'Nominal dasar', 'Total QRIS', 'Status', 'Dibayar (WIB)', 'Aktivasi (WIB)', 'Cek terakhir (WIB)'],
    rows: [...appOrders.values()].sort((a, b) => b.createdAt - a.createdAt).map(order => [
      order.id, order.uid, order.providerId || '', String(order.amount), String(order.totalAmount ?? order.amount),
      stateLabels[order.status] || order.status,
      wib(order.paidAt), wib(order.activatedAt), wib(order.checkedAt)
    ]),
    orderMeta: Object.fromEntries([...appOrders.values()].map(order => [order.id, {
      hasProof: Boolean(order.proofKey),
      proofUploadedAt: order.proofUploadedAt || 0,
      proofNote: order.proofNote || '',
      proofRejectedReason: order.proofRejectedReason || '',
      confirmedManually: order.confirmedManually === true
    }]))
  };
}

function metric(label, value, format = 'number') {
  return { label, value, format };
}

const stateLabels = {
  creating: 'Menyiapkan', pending: 'Menunggu', syncing: 'Sedang disinkronkan',
  paid: 'Lunas', expired: 'Kedaluwarsa', failed: 'Gagal', refunded: 'Refund'
};

function wib(value) {
  return value ? new Intl.DateTimeFormat('id-ID', {
    dateStyle: 'short', timeStyle: 'short', timeZone: 'Asia/Jakarta'
  }).format(value) : '';
}

function inRange(query, field, from, to) {
  return query.where(field, '>=', from).where(field, '<', to);
}

// Ambil dokumen dengan batas pengaman MAX_ROWS (5000) agar query laporan tidak menghabiskan kuota baca.
async function rows(query) {
  const result = await query.limit(MAX_ROWS + 1).get();
  if (result.size > MAX_ROWS) throw new Error('Data terlalu banyak. Persempit rentang laporan.');
  return result.docs;
}

async function count(query) {
  return (await query.count().get()).data().count;
}

function addTitle(titles, bookId, title) {
  if (!bookId) return;
  const entry = titles.get(bookId) || { label: title || bookId, count: 0 };
  entry.count++;
  titles.set(bookId, entry);
}

function titleRows(titles, label) {
  return [...titles.values()].sort((a, b) => b.count - a.count || a.label.localeCompare(b.label))
    .map(title => [title.label, label, String(title.count)]);
}
