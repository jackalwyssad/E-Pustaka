// Konstanta dan fungsi aturan bisnis inti E-Pustaka (masa aktif Plus, status pembayaran, dan rentang tanggal laporan).
// Diimpor oleh apiqris.js, payments.js, library.js, reader.js, dan reports.js.
export const DAY = 86_400_000;
export const PRICE = 90_000;
export const MIN_PLUS_PRICE = 1000;
export const MAX_QRIS_TOTAL = 10_000_000;
export const PERIOD = 30 * DAY;
export const LOAN_OPEN = ['aktif', 'diperpanjang'];

// Peminjaman dan pembaca harus menerima metadata publikasi yang sama.
export function isMediaReady(media) {
  const total = media.get('totalPages');
  const version = media.get('version');
  return Number.isInteger(total) && total > 0 && typeof version === 'string' && /^[\w-]{1,100}$/.test(version);
}

// Hitung ulang rentang masa aktif Plus (startsAt dan endsAt) dari daftar transaksi lunas yang tidak direfund penuh.
export function creditPeriods(payments) {
  const eligible = payments.filter(item =>
    item.activatedAt > 0 && (item.refundedAmount || 0) < (item.totalAmount ?? item.amount ?? PRICE));
  eligible.sort((a, b) => a.activatedAt - b.activatedAt || a.id.localeCompare(b.id));
  const credited = new Set();
  let startsAt = 0;
  let endsAt = 0;
  for (const item of eligible) {
    if (credited.has(item.id)) continue;
    credited.add(item.id);
    if (item.activatedAt >= endsAt) startsAt = item.activatedAt;
    endsAt = Math.max(endsAt, item.activatedAt) + PERIOD;
  }
  return { startsAt, endsAt };
}

// Validasi payload transaksi Midtrans QRIS dan petakan ke status internal (paid, pending, expired, failed, refunded, syncing).
export function paymentStatus(payment, orderId, amount = PRICE) {
  const grossAmount = String(payment.gross_amount);
  if (payment.order_id !== orderId || !payment.transaction_id ||
      !/^\d+(?:\.0{1,2})?$/.test(grossAmount) || Number(grossAmount) !== amount ||
      payment.currency !== 'IDR' || payment.payment_type !== 'qris') return 'syncing';
  switch (payment.transaction_status) {
    case 'settlement':
      return String(payment.status_code) === '200' &&
        (!payment.fraud_status || payment.fraud_status === 'accept') ? 'paid' : 'syncing';
    case 'pending': return 'pending';
    case 'expire': return 'expired';
    case 'deny':
    case 'cancel':
    case 'failure': return 'failed';
    case 'refund':
    case 'partial_refund': return 'refunded';
    default: return 'syncing';
  }
}

// Ubah pasangan tanggal YYYY-MM-DD (zona WIB / UTC+7) menjadi batas epoch milidetik [from, to) untuk query laporan.
export function reportWindow(start, end) {
  const date = value => {
    if (typeof value !== 'string' || !/^\d{4}-\d{2}-\d{2}$/.test(value)) throw new Error('Tanggal tidak valid.');
    const utc = Date.parse(value + 'T00:00:00Z');
    if (!Number.isFinite(utc) || new Date(utc).toISOString().slice(0, 10) !== value) {
      throw new Error('Tanggal tidak valid.');
    }
    return utc - 7 * 3_600_000;
  };
  const from = date(start);
  const to = date(end) + DAY;
  if (to <= from) throw new Error('Pilih rentang dengan tanggal akhir pada atau setelah tanggal mulai.');
  return { from, to };
}
