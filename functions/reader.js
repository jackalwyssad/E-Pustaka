// Handler rute pembaca buku privat (/reader/history, /reader/:id, /reader/:id/page/:n, /reader/:id/progress).
// Dipanggil dari http-api.js, mengambil halaman lewat adapter media.js, serta mengecek hak akses Plus/pinjaman dari domain.js dan payments.js.
import { createHash } from 'node:crypto';
import { Readable } from 'node:stream';
import { pipeline } from 'node:stream/promises';
import { DAY, LOAN_OPEN, isMediaReady } from './domain.js';
import { membershipCollection } from './payments.js';

const MAX_CACHED_PAGES = 30;
const MAX_CACHED_BYTES = 10 * 1024 * 1024;
const MAX_TRACKED_KEYS = 4000;
const pageBufferCache = new Map();
let cachedPageBytes = 0;
const recordedReadingEvents = new Set();
const recordedPlusBooks = new Set();

function getCachedPage(key) {
  const buf = pageBufferCache.get(key);
  if (!buf) return null;
  // Segarkan posisi LRU agar halaman yang baru dibaca tetap di cache.
  pageBufferCache.delete(key);
  pageBufferCache.set(key, buf);
  return buf;
}

function setCachedPage(key, buf) {
  if (!Buffer.isBuffer(buf) || buf.length === 0 || buf.length > 2 * 1024 * 1024) return;
  const previous = pageBufferCache.get(key);
  if (previous) {
    cachedPageBytes -= previous.length;
    pageBufferCache.delete(key);
  }
  while (pageBufferCache.size >= MAX_CACHED_PAGES || cachedPageBytes + buf.length > MAX_CACHED_BYTES) {
    const oldestKey = pageBufferCache.keys().next().value;
    if (!oldestKey) break;
    cachedPageBytes -= pageBufferCache.get(oldestKey).length;
    pageBufferCache.delete(oldestKey);
  }
  pageBufferCache.set(key, buf);
  cachedPageBytes += buf.length;
}

async function readStreamToBuffer(stream) {
  const chunks = [];
  for await (const chunk of stream) {
    chunks.push(Buffer.isBuffer(chunk) ? chunk : Buffer.from(chunk));
  }
  return Buffer.concat(chunks);
}

function rememberKey(set, key) {
  if (set.size >= MAX_TRACKED_KEYS) set.clear();
  set.add(key);
}

const wibDay = time => Math.floor((time + 7 * 3_600_000) / DAY);

export function nextStreak(lastRead, stored, now) {
  const gap = wibDay(now) - wibDay(lastRead);
  if (!lastRead || gap > 1) return 1;
  return Math.max(1, Number(stored) || 0) + (gap === 1 ? 1 : 0);
}

// Validasi hak baca (preview 20%, plus, atau loan), simpan progres, atau kirim stream gambar halaman JPG.
export async function readerRequest(db, openPage, req, res, path, user, mode = 'sandbox') {
  // Daftar maksimal 30 buku terakhir yang dibaca di mode Plus lengkap dengan sampul, penulis, dan total halaman.
  if (path === '/reader/history' && req.method === 'GET') {
    if (!user) return res.sendStatus(401);
    const list = await db.collection('readingProgress').doc(user.uid).collection('books')
      .orderBy('plusUpdatedAt', 'desc').limit(30).get();
    const books = await Promise.all(list.docs.map(async doc => {
      let title = doc.get('title') || 'Buku';
      let coverUrl = doc.get('coverUrl') || '';
      let author = doc.get('author') || '';
      let totalPages = doc.get('totalPages') || 0;
      if (!coverUrl || !totalPages) {
        try {
          const bookSnap = await db.collection('books').doc(doc.id).get();
          if (bookSnap?.exists) {
            if (!title || title === 'Buku') title = bookSnap.get('judul') || title;
            if (!coverUrl) coverUrl = bookSnap.get('urlSampul') || '';
            if (!author) author = bookSnap.get('penulis') || '';
            if (!totalPages) totalPages = bookSnap.get('jumlahHalaman') || 0;
          }
        } catch {
          // Abaikan bila lookup tambahan gagal agar daftar riwayat tetap tampil.
        }
      }
      return {
        id: doc.id,
        title,
        coverUrl,
        author,
        totalPages,
        page: doc.get('plusPage') || doc.get('page') || 1,
        updatedAt: doc.get('plusUpdatedAt') || doc.get('updatedAt') || 0
      };
    }));
    return res.json({ books });
  }
  // Hak mengulas tidak tergantung batas 30 judul pada daftar riwayat.
  const eligibility = /^\/reader\/([\w-]{1,120})\/review-eligibility$/.exec(path);
  if (eligibility && req.method === 'GET') {
    if (!user) return res.sendStatus(401);
    const record = await db.collection('readingProgress').doc(user.uid).collection('books').doc(eligibility[1]).get();
    return res.json({ readWithPlus: Number(record.get('plusUpdatedAt')) > 0 });
  }
  const match = /^\/reader\/([\w-]{1,120})(?:\/page\/([1-9][0-9]{0,5})|(\/progress))?$/.exec(path);
  if (!match) return res.sendStatus(404);
  const [, bookId, page, progress] = match;
  if ((progress && req.method !== 'POST') || (!progress && req.method !== 'GET')) return res.sendStatus(405);
  const access = req.query.access;
  if (!['preview', 'plus', 'loan'].includes(access)) return res.sendStatus(400);
  const now = Date.now();
  const [book, media] = await Promise.all([
    db.collection('books').doc(bookId).get(),
    db.collection('bookMedia').doc(bookId).get()
  ]);
  if (!book.exists || book.get('draft') === true) return res.status(404).json({ message: 'Buku sudah tidak tersedia.' });
  if (!isMediaReady(media)) {
    return res.status(409).json({ message: 'Halaman buku ini sedang disiapkan.' });
  }
  const total = media.get('totalPages');
  const version = media.get('version');

  // Mode cuplikan dibatasi 20% halaman awal; mode plus dan loan wajib login dengan masa akses aktif.
  const limit = access === 'preview' ? Math.max(1, Math.floor(total / 5)) : total;
  let endsAt = 0;
  let activeLoan;
  if (access !== 'preview') {
    if (!user) return res.status(401).json({ message: 'Silakan masuk untuk membaca.' });
    if (access === 'plus') {
      const member = await db.collection(membershipCollection(mode)).doc(user.uid).get();
      endsAt = member.get('endsAt') || 0;
    } else {
      const loans = await db.collection('loans').where('userId', '==', user.uid)
        .where('bookId', '==', bookId).get();
      for (const loan of loans.docs) {
        const due = loan.get('tanggalJatuhTempo') || 0;
        if (loan.get('secureReader') === true && LOAN_OPEN.includes(loan.get('status')) && due > endsAt) {
          activeLoan = loan.ref;
          endsAt = due;
        }
      }
    }
    if (endsAt <= now) return res.status(403).json({ message: 'Akses baca sudah berakhir atau belum aktif.' });
  }
  const ref = user && access !== 'preview'
    ? db.collection('readingProgress').doc(user.uid).collection('books').doc(bookId) : null;
  const bookTitle = book.get('judul') || 'Buku';
  const coverUrl = book.get('urlSampul') || '';
  const author = book.get('penulis') || '';
  // Simpan nomor halaman terakhir pengguna (serta kolom plusPage khusus riwayat mode Plus)
  if (progress) {
    const current = req.body?.page;
    if (!ref || !Number.isInteger(current) || current < 1 || current > limit) return res.sendStatus(400);
    // POST dikirim setelah halaman tampil. GET juga dipakai untuk pramuat sehingga tidak menghitung streak.
    const profile = db.collection('users').doc(user.uid);
    await db.runTransaction(async tx => {
      const account = await tx.get(profile);
      const completion = current === total ? await tx.get(ref) : null;
      const loan = activeLoan && await tx.get(activeLoan);
      if (loan && (!loan.exists || !LOAN_OPEN.includes(loan.get('status')) ||
          loan.get('userId') !== user.uid || loan.get('bookId') !== bookId ||
          loan.get('tanggalJatuhTempo') <= now)) {
        throw Object.assign(new Error('Akses baca sudah berakhir.'), { status: 403 });
      }
      const last = Number(account.get('terakhirBaca')) || 0;
      const stats = {};
      const firstCompletion = completion && !completion.get('completedAt');
      if (firstCompletion) stats.totalBukuDibaca = (Number(account.get('totalBukuDibaca')) || 0) + 1;
      if (last <= now) {
        stats.streakHari = nextStreak(last, account.get('streakHari'), now);
        stats.terakhirBaca = now;
      }
      // APK lama masih menaikkan total halaman pinjaman sendiri setelah POST.
      if (access === 'plus' || req.body.progressVersion === 2) {
        stats.totalHalamanDibaca = (Number(account.get('totalHalamanDibaca')) || 0) + 1;
      }
      if (Object.keys(stats).length) tx.set(profile, stats, { merge: true });
      if (loan && (loan.get('terakhirDibaca') || 0) <= now) {
        tx.update(activeLoan, { halamanTerakhir: current, terakhirDibaca: now, jumlahHalaman: total });
      }
      tx.set(ref, {
        ...(firstCompletion && { completedAt: now }),
        page: current, updatedAt: now, title: bookTitle, coverUrl, author, totalPages: total,
        ...(access === 'plus' && { plusPage: current, plusUpdatedAt: now })
      }, { merge: true });
    });
    if (access === 'plus') rememberKey(recordedPlusBooks, `${user.uid}:${bookId}`);
    return res.json({ saved: true });
  }
  // Jika tidak meminta nomor halaman, kembalikan metadata akses dan halaman terakhir yang tersimpan
  if (!page) {
    const progressDoc = ref ? await ref.get() : null;
    return res.json({
      title: book.get('judul') || 'Baca Buku',
      totalPages: total, pages: limit, endsAt, serverNow: now,
      savedPage: progressDoc?.get('page') || 0
    });
  }
  const pageNum = Number(page);
  if (pageNum > limit) return res.sendStatus(403);
  const storageKey = `books/${bookId}/${version}/${pageNum}.jpg`;
  let pageBuffer = getCachedPage(storageKey);
  if (!pageBuffer) {
    const image = await openPage(storageKey);
    if (!image) return res.status(404).json({ message: 'Halaman belum tersedia.' });
    pageBuffer = await readStreamToBuffer(image());
    setCachedPage(storageKey, pageBuffer);
  }
  // Catat pembacaan unik harian (WIB) dan pastikan riwayat Plus langsung tercatat sejak halaman pertama dibuka.
  if (access === 'plus') {
    const dayBucket = wibDay(now);
    const eventKey = `${user.uid}:${bookId}:${dayBucket}`;
    const writes = [];
    if (!recordedReadingEvents.has(eventKey)) {
      const id = createHash('sha256').update(JSON.stringify([user.uid, bookId, dayBucket])).digest('hex');
      const event = db.collection('readingEvents').doc(id);
      writes.push(
        event.create({ uid: user.uid, bookId, title: bookTitle || bookId, startedAt: now })
          .then(() => rememberKey(recordedReadingEvents, eventKey))
          .catch(error => {
            if (error.code === 6 || error.code === 'already-exists') {
              rememberKey(recordedReadingEvents, eventKey);
            } else {
              throw error;
            }
          })
      );
    }
    const plusProgressKey = `${user.uid}:${bookId}`;
    if (ref && !recordedPlusBooks.has(plusProgressKey)) {
      writes.push(
        ref.set({
          page: pageNum,
          updatedAt: now,
          title: bookTitle,
          coverUrl,
          author,
          totalPages: total,
          plusPage: pageNum,
          plusUpdatedAt: now
        }, { merge: true }).then(() => rememberKey(recordedPlusBooks, plusProgressKey))
      );
    }
    if (writes.length > 0) await Promise.all(writes);
  }
  res.type('image/jpeg');
  await pipeline(Readable.from([pageBuffer]), res);
}
