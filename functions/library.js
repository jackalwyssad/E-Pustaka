import { DAY, LOAN_OPEN } from './domain.js';

const OPEN_QUEUE = ['menunggu', 'tersedia'];
const idValid = value => typeof value === 'string' && /^[\w-]{1,120}$/.test(value);
const typeOf = data => data.tipe === 'kilat' ? 'kilat' : 'pinjam';
const stockKey = type => type === 'kilat' ? 'stokSesiKilat' : 'stokTersedia';
const active = (data, now) => LOAN_OPEN.includes(data.status) && data.tanggalJatuhTempo > now;
const fail = (message, status = 409) => { throw Object.assign(new Error(message), { status }); };

export async function libraryAction(db, user, input) {
  const action = input?.action;
  const uid = user.uid;
  const loans = db.collection('loans');
  const queues = db.collection('queue');
  const books = db.collection('books');
  const isLoanAction = action === 'return' || action === 'extend';
  const isQueueAction = action === 'claim' || action === 'cancel';
  if (!isLoanAction && !isQueueAction && !['borrow', 'join'].includes(action)) fail('Tindakan tidak valid.', 400);
  if (isLoanAction ? !idValid(input.loanId) : isQueueAction ? !idValid(input.queueId) : !idValid(input.bookId)) {
    fail('Identitas buku, pinjaman, atau antrean tidak valid.', 400);
  }
  return db.runTransaction(async tx => {
    const now = Date.now();
    const loan = isLoanAction ? await tx.get(loans.doc(input.loanId)) : null;
    const entry = isQueueAction ? await tx.get(queues.doc(input.queueId)) : null;
    if (loan && (!loan.exists || (loan.get('userId') !== uid && !(user.admin && action === 'return')))) {
      fail('Pinjaman tidak ditemukan.', 404);
    }
    if (entry && (!entry.exists || entry.get('userId') !== uid)) fail('Antrean tidak ditemukan.', 404);
    const bookId = loan?.get('bookId') || entry?.get('bookId') || input.bookId;
    if (!idValid(bookId)) fail('Buku tidak ditemukan.', 404);
    const book = await tx.get(books.doc(bookId));
    if (!book.exists) {
      if (action === 'return') {
        tx.update(loan.ref, { status: 'buku_dihapus', tanggalKembali: now });
        return { ok: true };
      }
      if (action === 'cancel') {
        tx.delete(entry.ref);
        return { ok: true };
      }
      fail('Buku tidak ditemukan.', 404);
    }
    const type = typeOf(loan?.data() || entry?.data() || input);
    const stockField = stockKey(type);
    const stock = Number(book.get(stockField) || 0);
    const waiting = (await tx.get(queues.where('bookId', '==', bookId)))
      .docs.filter(doc => OPEN_QUEUE.includes(doc.get('status')))
      .sort((a, b) => queueTime(a) - queueTime(b) || a.id.localeCompare(b.id));
    const sameType = waiting.filter(doc => typeOf(doc.data()) === type);
    const count = waiting.length;

    if (action === 'extend') {
      if (type !== 'pinjam' || loan.get('status') !== 'aktif' || !active(loan.data(), now)) {
        fail('Hanya pinjaman reguler aktif yang bisa diperpanjang satu kali.');
      }
      if (sameType.some(doc => doc.get('status') === 'menunggu')) fail('Buku ini masih memiliki antrean.');
      tx.update(loan.ref, { tanggalJatuhTempo: loan.get('tanggalJatuhTempo') + 3 * DAY, status: 'diperpanjang' });
      return { ok: true };
    }
    if (action === 'join') {
      if (sameType.some(doc => doc.get('userId') === uid)) fail('Anda sudah terdaftar dalam antrean.');
      const newEntry = queues.doc();
      const number = sameType.length + 1;
      const canReserve = stock > 0 && !sameType.some(doc => doc.get('status') === 'menunggu');
      const profile = book.data();
      let nextStock = stock - Number(canReserve);
      const startingStock = Number(profile.stokAwal || 0);
      if (type === 'pinjam' && count + 1 > startingStock * 2) {
        const configuredMax = Number(profile.stokMaksimal || startingStock);
        const expanded = Math.min(configuredMax, startingStock + Math.floor((count + 1 - startingStock * 2) / 3));
        nextStock = Math.max(nextStock, expanded - Math.max(0, startingStock - nextStock));
      }
      tx.create(newEntry, {
        id: newEntry.id, userId: uid, bookId, judulBuku: profile.judul || '', urlSampul: profile.urlSampul || '',
        nomorUrut: number, tanggalDaftar: now, status: canReserve ? 'tersedia' : 'menunggu', tipe: type
      });
      tx.update(book.ref, { jumlahAntrian: count + 1, [stockField]: nextStock });
      return { number };
    }
    if (action === 'cancel') {
      if (!OPEN_QUEUE.includes(entry.get('status'))) return { ok: true };
      const next = sameType.find(doc => doc.id !== entry.id && doc.get('status') === 'menunggu');
      if (entry.get('status') === 'tersedia' && next) tx.update(next.ref, { status: 'tersedia' });
      const free = entry.get('status') === 'tersedia' && !next;
      tx.delete(entry.ref);
      tx.update(book.ref, { jumlahAntrian: count - 1, ...(free && { [stockField]: stock + 1 }) });
      return { ok: true };
    }
    if (action === 'return') {
      if (!LOAN_OPEN.includes(loan.get('status'))) return { ok: true };
      let next;
      for (const candidate of sameType.filter(doc => doc.get('status') === 'menunggu')) {
        const candidateUid = candidate.get('userId');
        if (!idValid(candidateUid)) continue;
        const borrower = await readBorrower(db, tx, loans, candidateUid, now);
        if (canBorrow(borrower.existing, bookId, type)) {
          next = candidate;
          writeLoan(tx, loans, borrower.guard, book, candidateUid, type, now);
          tx.update(candidate.ref, { status: 'dipinjam', tanggalDipinjamOtomatis: now });
          break;
        }
      }
      tx.update(loan.ref, { status: 'dikembalikan', tanggalKembali: now });
      tx.update(book.ref, {
        [stockField]: stock + (next ? 0 : 1),
        ...(next && { jumlahAntrian: count - 1, jumlahPeminjam: Number(book.get('jumlahPeminjam') || 0) + 1 })
      });
      return { ok: true };
    }

    const { guard, existing } = await readBorrower(db, tx, loans, uid, now);
    if (!canBorrow(existing, bookId, type)) fail('Buku ini sudah aktif atau batas pinjaman tercapai.');
    if (action === 'claim' && entry.get('status') !== 'tersedia') fail('Giliran Anda belum tersedia.');
    if (action === 'borrow' && stock <= 0) fail('Stok habis. Silakan masuk antrean.');
    const newLoan = writeLoan(tx, loans, guard, book, uid, type, now);
    const ownWaiting = action === 'claim' ? [entry] : sameType.filter(doc => doc.get('userId') === uid);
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
    return { loanId: newLoan.id };
  });
}

function queueTime(doc) {
  return doc.get('tanggalAntri') || doc.get('tanggalDaftar') || doc.get('nomorUrut') || Number.MAX_SAFE_INTEGER;
}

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

function writeLoan(tx, loans, guard, book, uid, type, now) {
  const newLoan = loans.doc();
  const profile = book.data();
  tx.create(newLoan, {
    id: newLoan.id, userId: uid, bookId: book.id, judulBuku: profile.judul || '', urlSampul: profile.urlSampul || '',
    tipe: type, tanggalPinjam: now, tanggalJatuhTempo: now + (type === 'kilat' ? 2 * 3_600_000 : 7 * DAY),
    terakhirDibaca: now, halamanTerakhir: 1, jumlahHalaman: profile.jumlahHalaman || 0,
    status: 'aktif', secureReader: true
  });
  tx.set(guard, { updatedAt: now });
  return newLoan;
}

export async function settleOverdueLoans(db) {
  const now = Date.now();
  const snapshot = await db.collection('loans').where('status', 'in', LOAN_OPEN)
    .where('tanggalJatuhTempo', '>', 0).where('tanggalJatuhTempo', '<=', now).limit(30).get();
  for (const loan of snapshot.docs) {
    await libraryAction(db, { uid: loan.get('userId') }, { action: 'return', loanId: loan.id });
  }
}
