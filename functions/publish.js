// Layanan penerbitan PDF buku: render tiap halaman PDF ke JPG lewat scripts/render-book.py lalu unggah ke penyimpanan privat.
// Dipanggil oleh POST /admin/books/:bookId/pdf di http-api.js (dari index.js dan local-server.js) serta memperbarui koleksi Firestore bookMedia, books, dan loans.
import { restoreReservations } from './library.js';
import { isMediaReady } from './domain.js';
import { execFile } from 'node:child_process';
import { randomUUID } from 'node:crypto';
import { mkdtemp, rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { promisify } from 'node:util';
import { FieldValue } from 'firebase-admin/firestore';

const execFileAsync = promisify(execFile);
const rendererScript = fileURLToPath(new URL('./scripts/render-book.py', import.meta.url));
const BOOK_ID_PATTERN = /^[\w-]{1,120}$/;

function httpError(status, message) {
  return Object.assign(new Error(message), { status });
}

// Validasi berkas PDF, render halaman via PyMuPDF di folder sementara, simpan ke storage privat, dan perbarui metadata buku.
export async function publishBookPdf({ db, savePage, bookId, pdfBuffer }) {
  if (!BOOK_ID_PATTERN.test(bookId || '')) {
    throw httpError(400, 'Identitas buku tidak valid.');
  }
  if (!Buffer.isBuffer(pdfBuffer) || pdfBuffer.length === 0) {
    throw httpError(400, 'Berkas PDF kosong.');
  }
  if (!pdfBuffer.subarray(0, 1024).toString('latin1').includes('%PDF-')) {
    throw httpError(400, 'Berkas yang diunggah bukan dokumen PDF yang valid.');
  }

  const bookRef = db.collection('books').doc(bookId);
  if (!(await bookRef.get()).exists) {
    throw httpError(404, 'Data buku tidak ditemukan di katalog.');
  }

  const working = await mkdtemp(join(tmpdir(), 'epustaka-upload-'));
  const sourcePath = join(working, 'source.pdf');
  const version = randomUUID();
  try {
    // Panggil skrip Python render-book.py untuk mengubah setiap halaman PDF menjadi berkas <nomor>.jpg.
    await writeFile(sourcePath, pdfBuffer);
    const executable = process.platform === 'win32' ? 'python' : 'python3';
    let stdout = '';
    try {
      const result = await execFileAsync(executable, [rendererScript, sourcePath, working], {
        timeout: 120_000,
        maxBuffer: 1024 * 1024
      });
      stdout = result.stdout;
    } catch (error) {
      const stderr = String(error.stderr || error.message || '');
      if (/encrypted|password/i.test(stderr)) {
        throw httpError(400, 'PDF terkunci kata sandi. Gunakan PDF tanpa proteksi sandi.');
      }
      if (/not a pdf|cannot open|broken/i.test(stderr)) {
        throw httpError(400, 'Berkas PDF rusak atau tidak dapat dibaca.');
      }
      throw httpError(503, 'Server gagal merender halaman PDF. Pastikan Python & PyMuPDF terpasang.');
    }

    const count = Number(stdout.trim());
    if (!Number.isInteger(count) || count <= 0) {
      throw httpError(400, 'PDF tidak memiliki halaman yang dapat ditampilkan.');
    }

    // Simpan PDF asli dan unggah gambar JPG secara paralel per 4 halaman agar tidak membebani koneksi.
    const prefix = `books/${bookId}/${version}`;
    await savePage(`${prefix}/original.pdf`, sourcePath, 'application/pdf');
    for (let page = 1; page <= count; page += 4) {
      const group = Array.from({ length: Math.min(4, count - page + 1) }, (_, offset) => page + offset);
      await Promise.all(
        group.map(number => savePage(`${prefix}/${number}.jpg`, join(working, `${number}.jpg`), 'image/jpeg'))
      );
    }

    // Catat versi media terbaru dan hapus urlPdf/pdfUrl lama dari dokumen buku agar klien memakai secure reader.
    await publishBookMetadata(db, bookId, { version, totalPages: count });

    // Bersihkan juga tautan PDF lama pada dokumen pinjaman yang sudah ada untuk buku ini.
    try {
      const existing = await db.collection('loans').where('bookId', '==', bookId).get();
      if (!existing.empty) {
        const cleanBatch = db.batch();
        existing.docs.forEach(loan => {
          cleanBatch.update(loan.ref, {
            urlPdf: FieldValue.delete(),
            pdfUrl: FieldValue.delete()
          });
        });
        await cleanBatch.commit();
      }
    } catch (_) {}

    return { published: true, bookId, totalPages: count, version };
  } finally {
    await rm(working, { recursive: true, force: true });
  }
}

// Publikasi dan pemberian giliran menjadi satu transaksi. File harus selesai diunggah lebih dahulu.
export async function publishBookMetadata(db, bookId, media) {
  if (!isMediaReady({ get: key => media[key] })) throw httpError(400, 'Metadata buku tidak valid.');
  const bookRef = db.collection('books').doc(bookId);
  await db.runTransaction(async tx => {
    const book = await tx.get(bookRef);
    if (!book.exists) throw httpError(404, 'Buku sudah tidak tersedia.');
    await restoreReservations(db, tx, book, true);
    tx.set(db.collection('bookMedia').doc(bookId), {
      version: media.version, totalPages: media.totalPages, updatedAt: Date.now()
    });
    tx.update(bookRef, {
      draft: false, jumlahHalaman: media.totalPages, totalPages: media.totalPages,
      urlPdf: FieldValue.delete(), pdfUrl: FieldValue.delete()
    });
  });
}
