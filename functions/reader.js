// Handler rute pembaca buku privat (/reader/history, /reader/:id, /reader/:id/page/:n, /reader/:id/progress).
// Dipanggil dari http-api.js, mengambil halaman lewat adapter media.js, serta mengecek hak akses Plus/pinjaman dari domain.js dan payments.js.
import { createHash } from 'node:crypto';
import { pipeline } from 'node:stream/promises';
import { DAY, LOAN_OPEN } from './domain.js';
import { membershipCollection } from './payments.js';

// Validasi hak baca (preview 20%, plus, atau loan), simpan progres, atau kirim stream gambar halaman JPG.
export async function readerRequest(db, openPage, req, res, path, user, mode = 'sandbox') {
  // Daftar maksimal 30 buku terakhir yang dibaca di mode Plus
  if (path === '/reader/history' && req.method === 'GET') {
    if (!user) return res.sendStatus(401);
    const list = await db.collection('readingProgress').doc(user.uid).collection('books')
      .orderBy('plusUpdatedAt', 'desc').limit(30).get();
    return res.json({ books: list.docs.map(doc => ({
      id: doc.id, title: doc.get('title'), page: doc.get('plusPage'), updatedAt: doc.get('plusUpdatedAt')
    })) });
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
  if (!book.exists) return res.status(404).json({ message: 'Buku sudah tidak tersedia.' });
  const total = media.get('totalPages');
  const version = media.get('version');
  if (!Number.isInteger(total) || total < 1 || typeof version !== 'string' || !/^[\w-]{1,100}$/.test(version)) {
    return res.status(409).json({ message: 'Halaman buku ini sedang disiapkan.' });
  }

  // Mode cuplikan dibatasi 20% halaman awal; mode plus dan loan wajib login dengan masa akses aktif.
  const limit = access === 'preview' ? Math.max(1, Math.floor(total / 5)) : total;
  let endsAt = 0;
  if (access !== 'preview') {
    if (!user) return res.status(401).json({ message: 'Silakan masuk untuk membaca.' });
    if (access === 'plus') {
      const member = await db.collection(membershipCollection(mode)).doc(user.uid).get();
      endsAt = member.get('endsAt') || 0;
    } else {
      const loans = await db.collection('loans').where('userId', '==', user.uid)
        .where('bookId', '==', bookId).get();
      endsAt = Math.max(0, ...loans.docs.filter(loan =>
        loan.get('secureReader') === true && LOAN_OPEN.includes(loan.get('status'))
      ).map(loan => loan.get('tanggalJatuhTempo') || 0));
    }
    if (endsAt <= now) return res.status(403).json({ message: 'Akses baca sudah berakhir atau belum aktif.' });
  }
  const ref = user && access !== 'preview'
    ? db.collection('readingProgress').doc(user.uid).collection('books').doc(bookId) : null;
  // Simpan nomor halaman terakhir pengguna (serta kolom plusPage khusus riwayat mode Plus)
  if (progress) {
    const current = req.body?.page;
    if (!ref || !Number.isInteger(current) || current < 1 || current > limit) return res.sendStatus(400);
    await ref.set({
      page: current, updatedAt: now, title: book.get('judul') || 'Buku',
      ...(access === 'plus' && { plusPage: current, plusUpdatedAt: now })
    }, { merge: true });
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
  if (Number(page) > limit) return res.sendStatus(403);
  const image = await openPage(`books/${bookId}/${version}/${page}.jpg`);
  if (!image) return res.status(404).json({ message: 'Halaman belum tersedia.' });
  // Catat pembacaan unik harian (WIB) untuk statistik pembaca Plus tanpa menggandakan dokumen di hari yang sama.
  if (access === 'plus') {
    const id = createHash('sha256').update(JSON.stringify([
      user.uid, bookId, Math.floor((now + 7 * 3_600_000) / DAY)
    ])).digest('hex');
    const event = db.collection('readingEvents').doc(id);
    try {
      await event.create({ uid: user.uid, bookId, title: book.get('judul') || bookId, startedAt: now });
    } catch (error) {
      if (error.code !== 6 && error.code !== 'already-exists') throw error;
    }
  }
  res.type('image/jpeg');
  await pipeline(image(), res);
}
