import { test } from 'node:test';
import assert from 'node:assert/strict';
import { PassThrough, Readable } from 'node:stream';
import { DAY } from '../domain.js';
import { nextStreak, readerRequest } from '../reader.js';
import { MemoryDb } from './memory-db.js';

const midnight = Date.parse('2026-12-22T00:00:00+07:00');

test('streak berganti tepat pukul 00.00 WIB dan hanya satu kali per hari', () => {
  assert.equal(nextStreak(0, 0, midnight), 1);
  assert.equal(nextStreak(midnight - 1, 5, midnight), 6);
  assert.equal(nextStreak(midnight, 6, midnight + DAY - 1), 6);
  assert.equal(nextStreak(midnight, 6, midnight + DAY), 7);
  assert.equal(nextStreak(midnight - 1, 5, midnight + DAY), 1);
});

function library() {
  const db = new MemoryDb();
  db.values.set('books/b', { judul: 'Bumi' });
  db.values.set('bookMedia/b', { version: 'v1', totalPages: 12 });
  db.values.set('users/a', { nama: 'A', terakhirBaca: Date.now() - DAY, streakHari: 3, totalHalamanDibaca: 11 });
  db.values.set('memberships/a', { endsAt: Date.now() + DAY });
  db.values.set('loans/l', { userId: 'a', bookId: 'b', secureReader: true, status: 'aktif',
    tanggalJatuhTempo: Date.now() + DAY, tipe: 'pinjam' });
  return db;
}

async function progress(db, access, page, version = 2) {
  const res = {
    code: 200,
    status(code) { this.code = code; return this; },
    sendStatus(code) { return this.status(code); },
    json(payload) { this.payload = payload; }
  };
  const req = { method: 'POST', query: { access }, body: { page, progressVersion: version } };
  await readerRequest(db, null, req, res, '/reader/b/progress', { uid: 'a' });
  return res.code;
}

for (const mode of ['pinjam', 'kilat', 'plus']) {
  test('halaman pertama ' + mode + ' melanjutkan streak dan pembacaan lain hari ini tidak menambahnya', async () => {
    const db = library();
    const loan = db.values.get('loans/l');
    if (mode === 'kilat') loan.tipe = 'kilat';
    const plus = mode === 'plus';
    assert.equal(await progress(db, plus ? 'plus' : 'loan', 1), 200);
    const profile = db.values.get('users/a');
    assert.equal(profile.nama, 'A');
    assert.equal(profile.streakHari, 4);
    assert.equal(profile.totalHalamanDibaca, 12);
    assert.equal(db.values.get('loans/l').halamanTerakhir, plus ? undefined : 1);
    assert.equal(db.values.get('readingProgress/a/books/b').plusPage, plus ? 1 : undefined);
    assert.equal(await progress(db, plus ? 'loan' : 'plus', 2), 200);
    assert.equal(db.values.get('users/a').streakHari, 4);
    assert.equal(db.values.get('users/a').totalHalamanDibaca, 13);
  });
}

test('cuplikan, halaman tidak valid dan akses berakhir tidak mengubah streak', async () => {
  const db = library();
  const before = { ...db.values.get('users/a') };
  assert.equal(await progress(db, 'preview', 1), 400);
  assert.equal(await progress(db, 'loan', 13), 400);
  db.values.get('loans/l').status = 'dikembalikan';
  db.values.get('memberships/a').endsAt = 1;
  assert.equal(await progress(db, 'loan', 1), 403);
  assert.equal(await progress(db, 'plus', 1), 403);
  assert.deepEqual(db.values.get('users/a'), before);
});

test('klien pinjaman lama tetap menghitung total halaman sendiri', async () => {
  const db = library();
  assert.equal(await progress(db, 'loan', 5, 1), 200);
  assert.equal(db.values.get('users/a').totalHalamanDibaca, 11);
  assert.equal(db.values.get('users/a').streakHari, 4);
});

test('mengambil gambar berikutnya di latar belakang tidak dihitung sebagai membaca', async () => {
  const db = library();
  const before = { ...db.values.get('users/a') };
  const req = { method: 'GET', query: { access: 'loan' } };
  const output = new PassThrough();
  output.type = () => output;
  output.resume();
  await readerRequest(db, async () => () => Readable.from([Buffer.from('jpg')]),
    req, output, '/reader/b/page/3', { uid: 'a' });
  assert.deepEqual(db.values.get('users/a'), before);
  assert.equal(db.values.has('readingProgress/a/books/b'), false);
});
