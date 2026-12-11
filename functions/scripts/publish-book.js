// Skrip CLI untuk merender PDF lokal menjadi gambar halaman JPG dan menerbitkannya ke folder lokal (--local) atau Firebase Storage.
// Memanggil scripts/render-book.py, memakai localMediaDirectory dari media.js, serta memperbarui koleksi Firestore bookMedia, books, dan loans.
import { copyFile, mkdir, mkdtemp, rm } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import { execFileSync } from 'node:child_process';
import { randomUUID } from 'node:crypto';
import { fileURLToPath } from 'node:url';
import { applicationDefault, initializeApp } from 'firebase-admin/app';
import { FieldValue, getFirestore } from 'firebase-admin/firestore';
import { getStorage } from 'firebase-admin/storage';
import { localMediaDirectory } from '../media.js';

const [projectId, bucketName, bookId, source] = process.argv.slice(2);
if (!projectId || !bucketName || !/^[\w-]{1,120}$/.test(bookId || '') || !source) {
  throw new Error('Usage: node scripts/publish-book.js PROJECT PRIVATE_BUCKET|--local BOOK_ID LOCAL_PDF');
}
const app = initializeApp({ projectId, credential: applicationDefault() });
const db = getFirestore(app);
const book = db.collection('books').doc(bookId);
if (!(await book.get()).exists) throw new Error('Create the book metadata in the admin catalog first.');
const local = bucketName === '--local';
const bucket = local ? null : getStorage(app).bucket(bucketName);
const working = await mkdtemp(join(tmpdir(), 'epustaka-book-'));
const version = randomUUID();
try {
  // Render setiap halaman PDF ke berkas JPG di direktori sementara lewat PyMuPDF.
  const executable = process.platform === 'win32' ? 'python' : 'python3';
  const renderer = fileURLToPath(new URL('./render-book.py', import.meta.url));
  const count = Number(execFileSync(executable, [renderer, resolve(source), working], { encoding: 'utf8' }).trim());
  if (!Number.isInteger(count) || count <= 0) throw new Error('PDF has no renderable pages.');
  const prefix = `books/${bookId}/${version}`;
  const destination = local ? join(localMediaDirectory(), prefix) : null;
  if (destination) await mkdir(destination, { recursive: true });
  const publish = (sourcePath, filename, contentType) => destination
    ? copyFile(sourcePath, join(destination, filename))
    : bucket.upload(sourcePath, {
      destination: `${prefix}/${filename}`,
      metadata: { contentType, cacheControl: 'private, no-store' }
    });
  // Salin atau unggah PDF asli dan seluruh halaman JPG secara paralel per 4 berkas.
  await publish(resolve(source), 'original.pdf', 'application/pdf');
  for (let page = 1; page <= count; page += 4) {
    const group = Array.from({ length: Math.min(4, count - page + 1) }, (_, offset) => page + offset);
    await Promise.all(group.map(number => publish(join(working, `${number}.jpg`), `${number}.jpg`, 'image/jpeg')));
  }
  // Perbarui metadata media buku lalu bersihkan tautan PDF lama pada buku dan semua dokumen pinjamannya.
  const batch = db.batch();
  batch.set(db.collection('bookMedia').doc(bookId), { version, totalPages: count, updatedAt: Date.now() });
  batch.update(book, { jumlahHalaman: count, totalPages: count, urlPdf: FieldValue.delete(), pdfUrl: FieldValue.delete() });
  await batch.commit();
  const existing = await db.collection('loans').where('bookId', '==', bookId).get();
  const writer = db.bulkWriter();
  const cleanup = existing.docs.map(loan => writer.update(loan.ref, {
    urlPdf: FieldValue.delete(), pdfUrl: FieldValue.delete()
  }));
  const done = Promise.all(cleanup);
  await writer.close();
  await done;
  console.log(`Published ${count} pages for ${bookId}. Revoke any old public links at the previous host.`);
} finally {
  await rm(working, { recursive: true, force: true });
}
