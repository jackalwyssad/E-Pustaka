import { openQueue, reserveWaitingSlots, typeOf } from './library.js';
import { isMediaReady } from './domain.js';

// Perubahan katalog dari aplikasi admin. Jangan salin statistik dari form yang mungkin sudah lama terbuka.
const fail = (message, status = 400) => { throw Object.assign(new Error(message), { status }); };
const validId = id => typeof id === 'string' && /^[\w-]{1,120}$/.test(id);
const clean = value => typeof value === 'string' ? value.trim() : '';
const quantity = value => Number.isSafeInteger(value) && value >= 0 && value <= 1_000_000;

export async function saveCatalogBook(db, input) {
  const id = input?.id;
  if (id !== '' && !validId(id)) fail('Identitas buku tidak valid.');
  const { stokAwal, stokMaksimal, stokSesiKilat, kategoriId } = input;
  if (!clean(input.judul) || !clean(input.penulis) || !validId(kategoriId)) fail('Lengkapi judul, penulis, dan kategori.');
  if (![stokAwal, stokMaksimal, stokSesiKilat].every(quantity) || stokAwal > stokMaksimal) {
    fail('Periksa stok awal, maksimum, dan sesi kilat.');
  }
  const books = db.collection('books');
  const ref = id ? books.doc(id) : books.doc();
  return db.runTransaction(async tx => {
    const old = id ? (await tx.get(ref)).data() : null;
    if (id && !old) fail('Buku sudah tidak tersedia.', 404);
    if (old && (old.catalogRevision || 0) !== input.catalogRevision) fail('Data buku berubah. Buka kembali form.', 409);
    const category = await tx.get(db.collection('categories').doc(kategoriId));
    if (!category.exists) fail('Kategori sudah tidak tersedia.', 409);
    const patch = {
      judul: clean(input.judul), penulis: clean(input.penulis), sinopsis: clean(input.sinopsis),
      kategoriId, namaKategori: category.get('namaKategori'), urlSampul: clean(input.urlSampul),
      stokAwal, stokMaksimal, catalogRevision: (old?.catalogRevision || 0) + 1
    };
    if (!old) {
      tx.create(ref, { ...patch, id: ref.id, draft: true, tanggalUpload: Date.now(), jumlahHalaman: 0,
        stokTersedia: stokAwal, stokSesiKilat, jumlahPeminjam: 0, jumlahAntrian: 0, rataRating: 0, jumlahRating: 0 });
    } else {
      const extra = old.stokTambahan || 0;
      const previousBase = old.stokAwal ?? 5;
      const capacity = previousBase + extra;
      // Jika kedua angka diubah, gunakan perubahan stok awal sekali saja.
      // Jika hanya batas yang dinaikkan, aktifkan selisihnya tanpa menunggu ekspansi otomatis.
      const added = stokAwal === previousBase && quantity(old.stokMaksimal)
        ? Math.max(0, stokMaksimal - old.stokMaksimal) : 0;
      const newCapacity = Math.min(stokMaksimal, stokAwal + extra + added);
      const quickChange = stokSesiKilat !== input.originalQuick;
      if (quickChange && (!quantity(input.originalQuick) || input.originalQuick !== (old.stokSesiKilat ?? 3))) {
        fail('Stok sesi kilat berubah. Buka kembali form.', 409);
      }
      if (quickChange) patch.stokSesiKilat = stokSesiKilat;
      if (newCapacity !== capacity || stokAwal !== previousBase) {
        const free = (old.stokTersedia ?? previousBase) + newCapacity - capacity;
        if (free < 0) fail('Stok masih digunakan peminjam.', 409);
        patch.stokTersedia = free;
        patch.stokTambahan = newCapacity - stokAwal;
      }
      if (quickChange || patch.stokTersedia !== undefined) {
        const queues = await openQueue(db, tx, id);
        const regular = queues.filter(q => typeOf(q.data()) === 'pinjam');
        const quick = queues.filter(q => typeOf(q.data()) === 'kilat');
        if ((newCapacity < capacity && regular.length) ||
            (quickChange && stokSesiKilat < input.originalQuick && quick.length)) {
          fail('Tunggu antrean selesai sebelum mengubah stok.', 409);
        }
        const addRegular = newCapacity > capacity && regular.some(q => q.get('status') === 'menunggu');
        const addQuick = quickChange && stokSesiKilat > input.originalQuick && quick.some(q => q.get('status') === 'menunggu');
        if (addRegular || addQuick) {
          const media = await tx.get(db.collection('bookMedia').doc(id));
          if (old.draft || !isMediaReady(media)) fail('Halaman buku ini sedang disiapkan.', 409);
          const now = Date.now();
          if (addRegular) patch.stokTersedia = reserveWaitingSlots(db, tx, regular, patch.stokTersedia, now);
          if (addQuick) patch.stokSesiKilat = reserveWaitingSlots(db, tx, quick, stokSesiKilat, now);
        }
      }
      tx.update(ref, patch);
    }
    return { id: ref.id, catalogRevision: patch.catalogRevision };
  });
}

export async function editCategory(db, input) {
  if (!validId(input?.id)) fail('Kategori tidak valid.');
  const ref = db.collection('categories').doc(input.id);
  const name = clean(input.name).replace(/\s+/g, ' ');
  if (!name && input.remove !== true) fail('Nama kategori tidak boleh kosong.');
  return db.runTransaction(async tx => {
    if (!(await tx.get(ref)).exists) fail('Kategori sudah tidak tersedia.', 409);
    const books = (await tx.get(db.collection('books').where('kategoriId', '==', input.id))).docs;
    if (input.remove === true) {
      if (books.length) fail('Pindahkan buku ke kategori lain sebelum menghapus kategori ini.', 409);
      tx.delete(ref);
    } else {
      const categories = (await tx.get(db.collection('categories'))).docs;
      if (categories.some(c => c.id !== input.id && clean(c.get('namaKategori')).toLowerCase() === name.toLowerCase())) {
        fail('Nama kategori sudah dipakai.', 409);
      }
      tx.update(ref, { namaKategori: name });
      for (const book of books) tx.update(book.ref, { namaKategori: name });
    }
    return { ok: true };
  });
}
