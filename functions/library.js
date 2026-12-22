// Logika transaksi peminjaman buku, sesi kilat, perpanjangan, pengembalian, dan antrean di Firestore.
// Dipanggil oleh POST /library/action di http-api.js serta cron settleOverdueLoans di index.js dan local-server.js.
import { demoFor, loadDemo } from './loan-demo.js';
import { DAY, LOAN_OPEN, isMediaReady } from './domain.js';

const OPEN_QUEUE = ['menunggu', 'tersedia'];
const idValid = value => typeof value === 'string' && /^[\w-]{1,120}$/.test(value);
export const typeOf = data => data.tipe === 'kilat' ? 'kilat' : 'pinjam';
const stockKey = type => type === 'kilat' ? 'stokSesiKilat' : 'stokTersedia';
const active = (data, now) => LOAN_OPEN.includes(data.status) && data.tanggalJatuhTempo > now;
const fail = (message, status = 409) => { throw Object.assign(new Error(message), { status }); };

// Simpan pesan bersama transaksi. Firestore dapat mengulang transaksi, jadi jangan kirim FCM di sini.
function alert(tx, db, event, id, record, now) {
  tx.create(db.collection('libraryAlerts').doc(), {
    event, id, uid: record.userId, book: (record.judulBuku || 'Buku').slice(0, 180),
    queueId: record.autoQueueId || '', type: typeOf(record), dueAt: record.tanggalJatuhTempo || 0, createdAt: now, sendAt: now
  });
}

export async function openQueue(db, tx, bookId) {
  return (await tx.get(db.collection('queue').where('bookId', '==', bookId)))
    .docs.filter(doc => OPEN_QUEUE.includes(doc.get('status')))
    .sort((a, b) => queueTime(a) - queueTime(b) || a.get('nomorUrut') - b.get('nomorUrut') || a.id.localeCompare(b.id));
}

// Selesaikan semua pembacaan sebelum menulis. Firestore dapat mengulang transaksi.
export async function planReservations(db, tx, entries, free, now, recheck = false) {
  const release = [];
  const reserve = [];
  const eligible = async doc => {
    const uid = doc.get('userId');
    if (!idValid(uid)) return false;
    const { existing } = await readBorrower(db, tx, db.collection('loans'), uid, now);
    return canBorrow(existing, doc.get('bookId'), typeOf(doc.data()));
  };
  if (recheck) {
    for (const doc of entries) {
      if (doc.get('status') === 'tersedia' && !(await eligible(doc))) {
        release.push(doc);
        free++;
      }
    }
  }
  for (const doc of entries) {
    if (free <= 0) break;
    if (doc.get('status') !== 'menunggu' || !(await eligible(doc))) continue;
    reserve.push(doc);
    free--;
  }
  return {
    free, changed: release.length + reserve.length > 0,
    apply() {
      for (const doc of release) tx.update(doc.ref, { status: 'menunggu' });
      for (const doc of reserve) {
        tx.update(doc.ref, { status: 'tersedia' });
        alert(tx, db, 'available', doc.id, doc.data(), now);
      }
    }
  };
}

// Dipakai setelah kuota berubah dan saat halaman buku kembali tersedia.
export async function restoreReservations(db, tx, book, publishing = false) {
  if (!book.exists || (!publishing && book.get('draft') === true)) return;
  const queue = await openQueue(db, tx, book.id);
  if (!queue.length) return;
  if (!publishing && !isMediaReady(await tx.get(db.collection('bookMedia').doc(book.id)))) return;
  const now = Date.now();
  const plans = [];
  for (const type of ['pinjam', 'kilat']) {
    const entries = queue.filter(doc => typeOf(doc.data()) === type);
    if (!entries.length) continue;
    const key = stockKey(type);
    const plan = await planReservations(db, tx, entries, Number(book.get(key) || 0), now, true);
    if (plan.changed) plans.push({ key, plan });
  }
  for (const { key, plan } of plans) {
    plan.apply();
    tx.update(book.ref, { [key]: plan.free });
  }
}

async function refreshBorrowerQueues(db, uid, released) {
  const rows = await db.collection('queue').where('userId', '==', uid)
    .where('status', '==', released ? 'menunggu' : 'tersedia').get();
  const ids = new Set(rows.docs.map(doc => doc.get('bookId')).filter(idValid));
  for (const id of ids) {
    await db.runTransaction(async tx => {
      const book = await tx.get(db.collection('books').doc(id));
      await restoreReservations(db, tx, book);
    });
  }
}

export function reminderAt(loan) {
  const due = loan.tanggalJatuhTempo;
  const window = typeOf(loan) === 'kilat' ? 15 * 60_000 : DAY;
  const duration = due - (loan.tanggalPinjam || 0);
  return due - Math.min(window, Math.max(0, Math.floor(duration / 2)));
}

// Hitung ulang di dalam transaksi agar timer lama tidak menutup pinjaman yang sudah diperpanjang.
export async function processLoanDeadline(db, ref) {
  const borrower = await db.runTransaction(async tx => {
    const doc = await tx.get(ref);
    const data = doc.data();
    if (!data || !LOAN_OPEN.includes(data.status) || !(data.tanggalJatuhTempo > 0)) return;
    const now = Date.now();
    if (data.tanggalJatuhTempo <= now) return data.userId;
    if (data.remindedFor !== data.tanggalJatuhTempo && reminderAt(data) <= now) {
      alert(tx, db, 'due', doc.id, data, now);
      tx.update(ref, { remindedFor: data.tanggalJatuhTempo });
    }
  });
  if (borrower) await libraryAction(db, { uid: borrower }, { action: 'expire', loanId: ref.id });
}

// Jalankan aksi perpustakaan (borrow, claim, return, extend, join, cancel) secara atomik dalam satu transaksi Firestore.
export async function libraryAction(db, user, input) {
  const action = input?.action;
  const uid = user.uid;
  const loans = db.collection('loans');
  const queues = db.collection('queue');
  const books = db.collection('books');
  const returning = action === 'return' || action === 'expire';
  const isLoanAction = returning || action === 'extend';
  const isQueueAction = action === 'claim' || action === 'cancel';
  if (!isLoanAction && !isQueueAction && !['borrow', 'join'].includes(action)) fail('Tindakan tidak valid.', 400);
  if (isLoanAction ? !idValid(input.loanId) : isQueueAction ? !idValid(input.queueId) : !idValid(input.bookId)) {
    fail('Identitas buku, pinjaman, atau antrean tidak valid.', 400);
  }
  const result = await db.runTransaction(async tx => {
    const now = Date.now();
    const loan = isLoanAction ? await tx.get(loans.doc(input.loanId)) : null;
    const entry = isQueueAction ? await tx.get(queues.doc(input.queueId)) : null;
    if (loan && (!loan.exists || (loan.get('userId') !== uid && !(user.admin && action === 'return')))) {
      fail('Pinjaman tidak ditemukan.', 404);
    }
    if (entry && (!entry.exists || entry.get('userId') !== uid)) fail('Antrean tidak ditemukan.', 404);
    if (returning && !LOAN_OPEN.includes(loan.get('status'))) return { ok: true };
    const expired = returning && loan.get('tanggalJatuhTempo') > 0 && loan.get('tanggalJatuhTempo') <= now;
    if (action === 'expire' && !expired) return { ok: true };
    const bookId = loan?.get('bookId') || entry?.get('bookId') || input.bookId;
    if (!idValid(bookId)) fail('Buku tidak ditemukan.', 404);
    const book = await tx.get(books.doc(bookId));
    if (!book.exists) {
      if (returning) {
        tx.update(loan.ref, { status: 'buku_dihapus', tanggalKembali: now });
        return { ok: true, releasedBy: loan.get('userId') };
      }
      if (action === 'cancel') {
        tx.delete(entry.ref);
        return { ok: true };
      }
      fail('Buku tidak ditemukan.', 404);
    }
    const type = typeOf(loan?.data() || entry?.data() || input);
    const needsMedia = !returning && action !== 'cancel';
    const stockField = stockKey(type);
    const stock = Number(book.get(stockField) || 0);
    const waiting = await openQueue(db, tx, bookId);
    const sameType = waiting.filter(doc => typeOf(doc.data()) === type);
    const count = waiting.length;
    const ready = (needsMedia || (returning && sameType.length > 0)) &&
      book.get('draft') !== true && isMediaReady(await tx.get(db.collection('bookMedia').doc(bookId)));
    if (!ready && needsMedia) fail('Halaman buku ini sedang disiapkan.');
    const renumber = removed => {
      let position = 0;
      for (const doc of sameType) {
        if (removed.includes(doc.id)) continue;
        if (doc.get('nomorUrut') !== ++position) tx.update(doc.ref, { nomorUrut: position });
      }
    };

    // Perpanjangan hanya berlaku 1 kali untuk pinjaman reguler aktif tanpa antrean menunggu.
    if (action === 'extend') {
      if (type !== 'pinjam' || loan.get('status') !== 'aktif' || !active(loan.data(), now)) {
        fail('Hanya pinjaman reguler aktif yang bisa diperpanjang satu kali.');
      }
      if (sameType.some(doc => doc.get('status') === 'menunggu')) fail('Buku ini masih memiliki antrean.');
      const extra = loan.get('demoSeconds') ? loan.get('demoSeconds') * 1000 : 3 * DAY;
      const tanggalJatuhTempo = loan.get('tanggalJatuhTempo') + extra;
      tx.update(loan.ref, { tanggalJatuhTempo, status: 'diperpanjang', extendedAt: now });
      alert(tx, db, 'extended', loan.id, { ...loan.data(), tanggalJatuhTempo }, now);
      return { ok: true };
    }
    // Daftar antrean baru; reservasi langsung jika stok masih ada, dan naikkan stok otomatis saat antrean menumpuk.
    if (action === 'join') {
      if (waiting.some(doc => doc.get('userId') === uid)) fail('Anda sudah terdaftar dalam antrean.');
      const { existing } = await readBorrower(db, tx, loans, uid, now);
      if (existing.some(item => item.bookId === bookId)) fail('Buku ini sudah aktif atau batas pinjaman tercapai.');
      const newEntry = queues.doc();
      const number = sameType.length + 1;
      const profile = book.data();
      const initial = Number(profile.stokAwal || 0);
      const max = Number(profile.stokMaksimal || initial);
      const target = Math.min(Math.max(0, max - initial), Math.max(0, Math.floor((number - initial * 2) / 3)));
      const extra = type === 'pinjam' ? Math.max(0, target - (profile.stokTambahan || 0)) : 0;
      const plan = await planReservations(db, tx, sameType, stock + extra, now);
      let nextStock = plan.free;
      plan.apply();
      renumber([]);
      const canReserve = nextStock > 0 && canBorrow(existing, bookId, type);
      if (canReserve) nextStock--;
      const queued = {
        id: newEntry.id, userId: uid, bookId, judulBuku: profile.judul || '', urlSampul: profile.urlSampul || '',
        nomorUrut: number, tanggalDaftar: now, status: canReserve ? 'tersedia' : 'menunggu', tipe: type
      };
      tx.create(newEntry, queued);
      alert(tx, db, canReserve ? 'available' : 'queued', newEntry.id, queued, now);
      tx.update(book.ref, {
        jumlahAntrian: count + 1, [stockField]: nextStock,
        ...(extra > 0 && { stokTambahan: target })
      });
      return { number };
    }
    // Batalkan antrean; bila posisinya sedang tersedia, alihkan ke pengantre berikutnya atau kembalikan ke stok.
    if (action === 'cancel') {
      if (!OPEN_QUEUE.includes(entry.get('status'))) return { ok: true };
      const released = entry.get('status') === 'tersedia' ? 1 : 0;
      const remaining = sameType.filter(doc => doc.id !== entry.id);
      let free = stock + released;
      if (free && remaining.length && book.get('draft') !== true &&
          isMediaReady(await tx.get(db.collection('bookMedia').doc(bookId)))) {
        const plan = await planReservations(db, tx, remaining, free, now);
        free = plan.free;
        plan.apply();
      }
      tx.delete(entry.ref);
      renumber([entry.id]);
      tx.update(book.ref, { jumlahAntrian: count - 1, [stockField]: free });
      return { ok: true };
    }
    // Kembalikan buku; jika ada pengantre yang memenuhi syarat pinjam, langsung buat pinjaman otomatis untuknya.
    if (returning) {
      let next;
      for (const candidate of sameType) {
        if (!ready) break;
        if (candidate.get('status') !== 'menunggu') continue;
        const candidateUid = candidate.get('userId');
        if (!idValid(candidateUid)) continue;
        const borrower = await readBorrower(db, tx, loans, candidateUid, now);
        if (canBorrow(borrower.existing, bookId, type)) {
          next = candidate;
          await writeLoan(tx, db, borrower.guard, book, candidateUid, type, now, candidate.id);
          renumber([candidate.id]);
          tx.update(candidate.ref, { status: 'dipinjam', tanggalDipinjamOtomatis: now });
          break;
        }
      }
      tx.update(loan.ref, { status: 'dikembalikan', tanggalKembali: now });
      alert(tx, db, expired ? 'expired' : 'returned', loan.id, loan.data(), now);
      tx.update(book.ref, {
        [stockField]: stock + (next ? 0 : 1),
        ...(next && { jumlahAntrian: count - 1, jumlahPeminjam: Number(book.get('jumlahPeminjam') || 0) + 1 })
      });
      return { ok: true, releasedBy: loan.get('userId'), borrowedBy: next?.get('userId') };
    }

    // Aksi borrow (pinjam langsung) atau claim (ambil giliran antrean tersedia) dengan batas maksimal 3 pinjaman reguler.
    const { guard, existing } = await readBorrower(db, tx, loans, uid, now);
    if (!canBorrow(existing, bookId, type)) fail('Buku ini sudah aktif atau batas pinjaman tercapai.');
    if (action === 'claim' && entry.get('status') !== 'tersedia') fail('Giliran Anda belum tersedia.');
    if (action === 'borrow' && waiting.some(doc => doc.get('userId') === uid && typeOf(doc.data()) !== type)) {
      fail('Anda sudah terdaftar dalam antrean.');
    }
    if (action === 'borrow' && stock > 0) {
      for (const doc of sameType) {
        if (doc.get('status') !== 'menunggu') continue;
        if (doc.get('userId') === uid) break;
        const prior = await readBorrower(db, tx, loans, doc.get('userId'), now);
        if (canBorrow(prior.existing, bookId, type)) fail('Buku ini masih memiliki antrean.');
      }
    }
    if (action === 'borrow' && stock <= 0) fail('Stok habis. Silakan masuk antrean.');
    const newLoan = await writeLoan(tx, db, guard, book, uid, type, now);
    const ownWaiting = action === 'claim' ? [entry] : sameType.filter(doc => doc.get('userId') === uid);
    renumber(ownWaiting.map(doc => doc.id));
    let released = 0;
    for (const doc of ownWaiting) {
      if (action === 'borrow' && doc.get('status') === 'tersedia') released++;
      tx.update(doc.ref, { status: 'dipinjam' });
    }
    tx.update(book.ref, {
      [stockField]: stock - (action === 'borrow' ? 1 : 0) + released,
      jumlahPeminjam: Number(book.get('jumlahPeminjam') || 0) + 1,
      jumlahAntrian: count - ownWaiting.length
    });
    return { loanId: newLoan.id, borrowedBy: uid };
  });
  // Transaksi asal sudah berhasil. Jangan laporkan sebagai gagal bila sinkronisasi lanjutan perlu dicoba ulang.
  const { releasedBy, borrowedBy, ...response } = result;
  for (const [account, released] of [[releasedBy, true], [borrowedBy, false]]) {
    if (!account) continue;
    try {
      await refreshBorrowerQueues(db, account, released);
    } catch (error) {
      console.warn('Gagal menyegarkan antrean setelah perubahan kuota', error.code || error.name);
    }
  }
  return response;
}

function queueTime(doc) {
  return doc.get('tanggalAntri') || doc.get('tanggalDaftar') || doc.get('nomorUrut') || Number.MAX_SAFE_INTEGER;
}

// Baca dokumen lock per pengguna agar dua permintaan pinjam paralel tidak melewati kuota pinjaman.
async function readBorrower(db, tx, loans, uid, now) {
  const guard = db.collection('libraryBorrowLocks').doc(uid);
  await tx.get(guard);
  const existing = (await tx.get(loans.where('userId', '==', uid).where('status', 'in', LOAN_OPEN)))
    .docs.map(doc => doc.data()).filter(data => active(data, now));
  return { guard, existing };
}

function canBorrow(existing, bookId, type) {
  return !existing.some(data => data.bookId === bookId) &&
    (type === 'kilat' || existing.filter(data => typeOf(data) === 'pinjam').length < 3);
}

// Baca setelan dalam transaksi yang sama untuk pinjaman langsung, klaim, dan antrean otomatis.
async function writeLoan(tx, db, guard, book, uid, type, now, queueId = null) {
  const demo = demoFor(await loadDemo(db, tx), uid);
  const demoSeconds = type === 'kilat' ? demo?.quickSeconds : demo?.regularSeconds;
  const duration = demoSeconds ? demoSeconds * 1000 : (type === 'kilat' ? 2 * 3_600_000 : 7 * DAY);
  const newLoan = db.collection('loans').doc();
  const profile = book.data();
  const record = {
    id: newLoan.id, userId: uid, bookId: book.id, judulBuku: profile.judul || '', urlSampul: profile.urlSampul || '',
    tipe: type, tanggalPinjam: now, tanggalJatuhTempo: now + duration,
    ...(demoSeconds && { demoSeconds }),
    terakhirDibaca: now, halamanTerakhir: 1, jumlahHalaman: profile.jumlahHalaman || 0,
    status: 'aktif', secureReader: true, ...(queueId && { autoQueueId: queueId })
  };
  tx.create(newLoan, record);
  alert(tx, db, queueId ? 'auto' : 'borrowed', newLoan.id, record, now);
  tx.set(guard, { updatedAt: now });
  return newLoan;
}

// Tutup hingga 30 pinjaman aktif yang sudah lewat jatuh tempo agar stok kembali tersedia atau berpindah ke antrean.
export async function settleOverdueLoans(db) {
  const now = Date.now();
  const snapshot = await db.collection('loans').where('status', 'in', LOAN_OPEN)
    .where('tanggalJatuhTempo', '>', 0).where('tanggalJatuhTempo', '<=', now).limit(30).get();
  for (const loan of snapshot.docs) {
    await libraryAction(db, { uid: loan.get('userId') }, { action: 'expire', loanId: loan.id });
  }
}
