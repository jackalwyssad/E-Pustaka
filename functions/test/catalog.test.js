import test from 'node:test';
import assert from 'node:assert/strict';
import { MemoryDb } from './memory-db.js';
import { saveCatalogBook, editCategory } from '../catalog.js';
import { libraryAction } from '../library.js';
import { changeRole } from '../user-role.js';
import { createApiHandler } from '../http-api.js';
import { createLocalApp } from '../local-app.js';

const form = {
  id: '', judul: 'Judul', penulis: 'Penulis', kategoriId: 'c',
  stokAwal: 1, stokMaksimal: 2, stokSesiKilat: 1
};
async function fixture() {
  const db = new MemoryDb();
  db.values.set('categories/c', { namaKategori: 'Awal' });
  const saved = await saveCatalogBook(db, form);
  const book = () => db.values.get('books/' + saved.id);
  const act = (uid, action, data = {}) => libraryAction(db, { uid }, { action, bookId: saved.id, ...data });
  return { db, book, act, saved, edit: { ...form, ...saved, originalQuick: 1 } };
}

test('draf tanpa PDF tidak bisa dipinjam atau diantre dan stok tetap utuh', async () => {
  const { db, book, act, saved } = await fixture();
  assert.equal(book().draft, true);
  db.values.set('bookMedia/' + saved.id, { version: 'v', totalPages: 1 });
  for (const action of ['borrow', 'join']) await assert.rejects(act('one', action), { status: 409 });
  assert.equal(book().stokTersedia, 1);
  book().draft = false;
  await act('one', 'borrow');
  assert.equal(book().stokTersedia, 0);
});

test('perubahan stok tidak menimpa transaksi baru atau stok yang dipakai', async () => {
  const { db, book, edit } = await fixture();
  Object.assign(book(), { stokTersedia: 0, stokSesiKilat: 0, jumlahPeminjam: 7, rataRating: 4 });
  await assert.rejects(saveCatalogBook(db, { ...edit, stokAwal: 0 }), { status: 409 });
  await assert.rejects(saveCatalogBook(db, { ...edit, stokSesiKilat: 3 }), { status: 409 });
  await assert.rejects(saveCatalogBook(db, { ...edit, stokAwal: 3 }), { status: 400 });
  const updated = await saveCatalogBook(db, { ...edit, stokAwal: 2 });
  assert.equal(book().stokTersedia, 1);
  assert.equal(book().stokSesiKilat, 0);
  assert.equal(book().rataRating, 4);
  assert.equal(book().jumlahPeminjam, 7);
  assert.equal(updated.catalogRevision, 2);
  await assert.rejects(saveCatalogBook(db, edit), { status: 409 });
});

test('nama kategori ikut berubah di buku dan kategori terpakai tidak dapat dihapus', async () => {
  const { db, book, edit, saved } = await fixture();
  db.values.set('categories/other', { namaKategori: 'Novel' });
  await assert.rejects(editCategory(db, { id: 'c', name: ' novel ' }), { status: 409 });
  await editCategory(db, { id: 'c', name: '  Cerita   Rakyat ' });
  assert.equal(book().namaKategori, 'Cerita Rakyat');
  await saveCatalogBook(db, { ...edit, namaKategori: 'Awal' });
  assert.equal(book().namaKategori, 'Cerita Rakyat');
  await assert.rejects(editCategory(db, { id: 'c', remove: true }), { status: 409 });
  db.values.delete('books/' + saved.id);
  await editCategory(db, { id: 'c', remove: true });
  assert.equal(db.values.has('categories/c'), false);
  await assert.rejects(saveCatalogBook(db, form), { status: 409 });
});

test('slot ekspansi hanya ditambahkan sekali, bisa diklaim, lalu urutan diperbarui', async () => {
  const { db, book, act, saved } = await fixture();
  db.values.set('bookMedia/' + saved.id, { version: 'v', totalPages: 5 });
  book().draft = false;
  await act('a', 'borrow');
  for (const id of ['b', 'c', 'd', 'e', 'f', 'g']) await act(id, 'join');
  const queue = async () => (await db.collection('queue').get()).docs.map(d => d.data());
  const reserved = (await queue()).filter(q => q.status === 'tersedia');
  assert.deepEqual(reserved.map(q => q.userId), ['b']);
  assert.equal(book().stokTersedia, 0);
  await act('b', 'claim', { queueId: reserved[0].id });
  assert.deepEqual((await queue()).filter(q => q.status === 'menunggu').map(q => q.nomorUrut), [1, 2, 3, 4, 5]);
  await act('h', 'join');
  assert.equal(book().stokTersedia, 0);
  assert.equal(book().stokTambahan, 1);
  assert.equal((await queue()).some(q => q.status === 'tersedia'), false);
});

test('pengembalian tetap berhasil saat media hilang tanpa memberi pinjaman rusak', async () => {
  const { db, book, act, saved } = await fixture();
  db.values.set('bookMedia/' + saved.id, { version: 'v', totalPages: 4 });
  book().draft = false;
  const { loanId } = await act('a', 'borrow');
  await act('b', 'join');
  db.values.delete('bookMedia/' + saved.id);
  await act('a', 'return', { loanId });
  assert.equal(book().stokTersedia, 1);
  assert.equal((await db.collection('loans').get()).docs.length, 1);
});

test('peran memakai klaim Firebase dan menjaga klaim lain, tidak mengubah akun sendiri', async () => {
  const db = new MemoryDb();
  db.values.set('users/m', { role: 'member' });
  const users = { a: { customClaims: { admin: true } }, m: { emailVerified: true, customClaims: { other: 'ok' } } };
  const auth = {
    getUser: async uid => users[uid],
    setCustomUserClaims: async (uid, claims) => { users[uid].customClaims = claims; }
  };
  const admin = { uid: 'a', admin: true };
  const promote = { uid: 'm', role: 'admin' };
  await assert.rejects(changeRole(db, auth, admin, { uid: 'a', role: 'member' }), { status: 409 });
  await changeRole(db, auth, admin, promote);
  assert.deepEqual(users.m.customClaims, { other: 'ok', admin: true });
  assert.equal(db.values.get('users/m').role, 'admin');
  await changeRole(db, auth, admin, { uid: 'm', role: 'member' });
  assert.equal(users.m.customClaims.admin, false);
  users.m.emailVerified = false;
  await assert.rejects(changeRole(db, auth, admin, promote), { status: 409 });
  users.a.customClaims.admin = false;
  await assert.rejects(changeRole(db, auth, admin, promote), { status: 403 });
});

test('rute katalog dan peran hanya untuk admin, respons simpan memuat revisi', async t => {
  const db = new MemoryDb();
  db.values.set('categories/c', { namaKategori: 'Kategori' });
  const server = createLocalApp(createApiHandler({
    db, createPayments: () => ({}), verifyIdToken: async uid => ({ uid, admin: uid === 'admin' })
  })).listen(0, '127.0.0.1');
  await new Promise(resolve => server.once('listening', resolve));
  t.after(() => new Promise(resolve => server.close(resolve)));
  const post = (uid, path) => fetch('http://127.0.0.1:' + server.address().port + '/admin/' + path, {
    method: 'POST', headers: { 'Content-Type': 'application/json', Authorization: 'Bearer ' + uid },
    body: JSON.stringify(form)
  });
  for (const path of ['users/role', 'catalog/book', 'catalog/category']) {
    assert.equal((await post('member', path)).status, 403);
  }
  const response = await post('admin', 'catalog/book');
  assert.equal(response.status, 200);
  assert.equal((await response.json()).catalogRevision, 1);
});

test('versi media yang tidak bisa dibuka pembaca tidak mengurangi stok', async () => {
  const { db, book, act, saved } = await fixture();
  book().draft = false;
  for (const version of [123, '', 'salah/versi']) {
    db.values.set('bookMedia/' + saved.id, { version, totalPages: 4 });
    await assert.rejects(act('a', 'borrow'), { status: 409 });
    await assert.rejects(act('a', 'join'), { status: 409 });
  }
  assert.equal(book().stokTersedia, 1);
  assert.equal(book().jumlahAntrian, 0);
});
