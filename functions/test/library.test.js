import { test } from 'node:test';
import assert from 'node:assert/strict';
import { MemoryDb } from './memory-db.js';
import { saveDemo } from '../loan-demo.js';
import { DAY } from '../domain.js';
import { libraryAction, processLoanDeadline, reminderAt } from '../library.js';
import { deliverAlert, registerDevice } from '../library-push.js';
import { watchSchedule, nextLoanTime } from '../library-scheduler.js';

function library() {
  const db = new MemoryDb();
  db.values.set('bookMedia/b', { version: 'v1', totalPages: 10 });
  db.values.set('books/b', { judul: 'Bumi', stokTersedia: 1, stokAwal: 1, stokSesiKilat: 1 });
  return db;
}
const events = db => [...db.values].filter(([key]) => key.startsWith('libraryAlerts/')).map(([, v]) => v);
const getLoan = async (db, tipe = 'pinjam') => {
  const { loanId } = await libraryAction(db, { uid: 'reader' }, { action: 'borrow', bookId: 'b', tipe });
  return db.collection('loans').doc(loanId);
};

test('perpanjangan membatalkan timer lama, cek dari HP tidak bisa mengakhiri pinjaman lebih awal', async () => {
  const db = library();
  const ref = await getLoan(db);
  const old = (await ref.get()).data();
  assert.equal(old.tanggalJatuhTempo - old.tanggalPinjam, 7 * DAY);
  assert.equal(nextLoanTime(old), old.tanggalJatuhTempo - DAY);
  await libraryAction(db, { uid: 'reader' }, { action: 'extend', loanId: ref.id });
  await processLoanDeadline(db, ref);
  await libraryAction(db, { uid: 'reader' }, { action: 'expire', loanId: ref.id });
  const current = (await ref.get()).data();
  assert.equal(current.tanggalJatuhTempo, old.tanggalJatuhTempo + 3 * DAY);
  assert.equal(current.status, 'diperpanjang');
  assert.deepEqual(events(db).map(x => x.event), ['borrowed', 'extended']);
  await libraryAction(db, { uid: 'admin', admin: true }, { action: 'return', loanId: ref.id });
  await processLoanDeadline(db, ref);
  assert.equal(db.values.get('books/b').stokTersedia, 1);
  assert.equal(events(db).at(-1).uid, 'reader');
  assert.equal(events(db).at(-1).event, 'returned');
});

test('sesi kilat diingatkan sekali lalu beralih ke pengantre saat habis', async () => {
  const db = library();
  const ref = await getLoan(db, 'kilat');
  const loan = (await ref.get()).data();
  assert.equal(loan.tanggalJatuhTempo - loan.tanggalPinjam, 2 * 3_600_000);
  assert.equal(reminderAt(loan), loan.tanggalJatuhTempo - 900_000);
  await libraryAction(db, { uid: 'next' }, { action: 'join', bookId: 'b', tipe: 'kilat' });
  const now = Date.now();
  await ref.update({ tanggalPinjam: now - 40_000, tanggalJatuhTempo: now + 20_000 });
  assert.equal(nextLoanTime((await ref.get()).data()), now - 10_000);
  await processLoanDeadline(db, ref);
  await processLoanDeadline(db, ref);
  assert.equal(nextLoanTime((await ref.get()).data()), now + 20_000);
  await ref.update({ tanggalJatuhTempo: now - 1 });
  await processLoanDeadline(db, ref);
  await processLoanDeadline(db, ref);
  assert.equal((await ref.get()).get('status'), 'dikembalikan');
  assert.equal(db.values.get('books/b').stokSesiKilat, 0);
  assert.equal(db.values.get('books/b').jumlahAntrian, 0);
  assert.deepEqual(events(db).map(x => [x.event, x.uid]), [
    ['borrowed', 'reader'], ['queued', 'next'], ['due', 'reader'], ['auto', 'next'], ['expired', 'reader']
  ]);
  assert.equal(events(db)[3].queueId, events(db)[1].id);
});

test('pelepasan reservasi memberi tahu pengantre berikutnya', async () => {
  const db = library();
  for (const uid of ['one', 'two']) await libraryAction(db, { uid }, { action: 'join', bookId: 'b' });
  await libraryAction(db, { uid: 'one' }, { action: 'cancel', queueId: events(db)[0].id });
  assert.equal(events(db).at(-1).event, 'available');
  assert.equal(events(db).at(-1).uid, 'two');
});

test('token terikat akun, pengiriman prioritas tinggi, token mati dibersihkan, pesan tidak diulang', async () => {
  const db = library();
  const token = 'token'.repeat(30);
  const register = (auth, uid, enabled) => registerDevice(db, auth, { uid, token, enabled });
  await assert.rejects(register('other', 'reader', true), { status: 400 });
  await register('other', 'other', true);
  await register('reader', 'reader', true);
  await register('other', 'other', false);
  await getLoan(db);
  const ref = (await db.collection('libraryAlerts').get()).docs[0].ref;
  const sent = [];
  const fcm = { sendEachForMulticast: async payload => {
    sent.push(payload);
    return { responses: [{ success: false, error: { code: 'messaging/registration-token-not-registered' } }] };
  } };
  await deliverAlert(db, ref, fcm);
  await deliverAlert(db, ref, fcm);
  assert.equal(sent.length, 1);
  assert.equal(sent[0].android.priority, 'high');
  assert.equal(sent[0].data.uid, 'reader');
  assert.deepEqual(sent[0].tokens, [token]);
  assert.equal((await db.collection('libraryDevices').get()).docs.length, 0);
  assert.equal(events(db).length, 0);
});

test('pengiriman sementara gagal dijadwalkan ulang dan pengingat yang basi dibuang', async () => {
  const db = library();
  await registerDevice(db, 'reader', { uid: 'reader', token: 'token'.repeat(30), enabled: true });
  const loan = await getLoan(db);
  const ref = (await db.collection('libraryAlerts').get()).docs[0].ref;
  const fcm = { sendEachForMulticast: async () => { throw new Error('offline'); } };
  await assert.rejects(deliverAlert(db, ref, fcm), /offline/);
  assert.ok(events(db)[0].sendAt > Date.now());
  await ref.update({ sendAt: 0, event: 'due' });
  await loan.update({ status: 'dikembalikan' });
  await deliverAlert(db, ref, fcm);
  assert.equal(events(db).length, 0);
});

test('timer bekerja tanpa snapshot baru dan membatalkan jadwal jika dokumen berubah atau hilang', async t => {
  t.mock.timers.enable({ apis: ['setTimeout', 'Date'], now: 1000 });
  const fired = [];
  let emit;
  const stop = watchSchedule({ onSnapshot: fn => { emit = fn; return () => {}; } }, x => x.at, ref => fired.push(ref));
  const change = (type, id, at) => emit({ docChanges: () => [{ type, doc: { id, ref: id, data: () => ({ at }) } }] });
  change('added', 'a', 1010);
  change('added', 'b', 1010);
  change('modified', 'a', 1020);
  change('removed', 'b');
  t.mock.timers.tick(10);
  assert.deepEqual(fired, []);
  t.mock.timers.tick(10);
  assert.deepEqual(fired, ['a']);
  stop();
});

test('pengembalian otomatis tanpa antrean memulihkan stok tepat sekali walau HP dan server sama-sama mengecek', async () => {
  const db = library();
  const loan = await getLoan(db);
  await loan.update({ tanggalJatuhTempo: Date.now() - 1 });
  await processLoanDeadline(db, loan);
  await libraryAction(db, { uid: 'reader' }, { action: 'expire', loanId: loan.id });
  assert.equal(db.values.get('books/b').stokTersedia, 1);
  assert.deepEqual(events(db).map(m => m.event), ['borrowed', 'expired']);
});

async function enableDemo(db, userId = 'reader') {
  db.values.set('users/' + userId, { nama: 'Demo' });
  await saveDemo(db, 'admin', { enabled: true, userId, regularSeconds: 60, quickSeconds: 30 });
}

test('demo hanya memengaruhi pinjaman baru akun pilihan dan durasi perpanjangan mengikuti pinjaman', async () => {
  const db = library();
  const old = await getLoan(db);
  const before = (await old.get()).data();
  await enableDemo(db);
  assert.deepEqual((await old.get()).data(), before);
  await libraryAction(db, { uid: 'reader' }, { action: 'return', loanId: old.id });
  const ref = await getLoan(db);
  const loan = (await ref.get()).data();
  assert.equal(loan.demoSeconds, 60);
  assert.equal(loan.tanggalJatuhTempo - loan.tanggalPinjam, 60_000);
  assert.equal(nextLoanTime(loan), loan.tanggalPinjam + 30_000);
  await saveDemo(db, 'admin', { enabled: false });
  await libraryAction(db, { uid: 'reader' }, { action: 'extend', loanId: ref.id });
  assert.equal((await ref.get()).get('tanggalJatuhTempo'), loan.tanggalJatuhTempo + 60_000);
  await libraryAction(db, { uid: 'reader' }, { action: 'return', loanId: ref.id });
  const normal = (await (await getLoan(db)).get()).data();
  assert.equal(normal.tanggalJatuhTempo - normal.tanggalPinjam, 7 * DAY);
});

test('kilat demo berakhir otomatis dan memberikan slot normal kepada akun lain', async () => {
  const db = library();
  await enableDemo(db);
  const ref = await getLoan(db, 'kilat');
  const loan = (await ref.get()).data();
  assert.equal(loan.tanggalJatuhTempo - loan.tanggalPinjam, 30_000);
  assert.equal(nextLoanTime(loan), loan.tanggalPinjam + 15_000);
  await libraryAction(db, { uid: 'next' }, { action: 'join', bookId: 'b', tipe: 'kilat' });
  await ref.update({ tanggalJatuhTempo: Date.now() - 1 });
  await processLoanDeadline(db, ref);
  const next = db.values.get('loans/' + events(db).find(e => e.event === 'auto').id);
  assert.equal(next.userId, 'next');
  assert.equal(next.tanggalJatuhTempo - next.tanggalPinjam, 7_200_000);
  assert.equal(next.demoSeconds, undefined);
  assert.equal(events(db).at(-1).event, 'expired');
});

test('klaim dan peminjaman otomatis membaca durasi saat giliran mulai', async () => {
  const db = library();
  await libraryAction(db, { uid: 'reader' }, { action: 'join', bookId: 'b' });
  await enableDemo(db);
  const { loanId } = await libraryAction(db, { uid: 'reader' }, { action: 'claim', queueId: events(db)[0].id });
  assert.equal(db.values.get('loans/' + loanId).demoSeconds, 60);
  await libraryAction(db, { uid: 'next' }, { action: 'join', bookId: 'b' });
  await enableDemo(db, 'next');
  await libraryAction(db, { uid: 'reader' }, { action: 'return', loanId });
  const next = db.values.get('loans/' + events(db).find(e => e.event === 'auto').id);
  assert.equal(next.demoSeconds, 60);
  assert.equal(next.userId, 'next');
});

test('pemanggil tidak dapat memaksakan durasi sendiri melalui permintaan pinjam', async () => {
  const db = library();
  await enableDemo(db, 'other');
  const { loanId } = await libraryAction(db, { uid: 'reader' }, { action: 'borrow', bookId: 'b', demoSeconds: 10 });
  const loan = db.values.get('loans/' + loanId);
  assert.equal(loan.demoSeconds, undefined);
  assert.equal(loan.tanggalJatuhTempo - loan.tanggalPinjam, 7 * DAY);
});

test('perubahan demo memberi sinyal hanya pada profil yang terdampak', async () => {
  const db = library();
  for (const uid of ['a', 'b', 'c']) db.values.set('users/' + uid, { nama: uid });
  const revision = uid => db.values.get('users/' + uid).loanDemoRevision;
  const set = (userId, regularSeconds) => saveDemo(db, 'admin', {
    enabled: true, userId, regularSeconds, quickSeconds: 30
  });
  await set('a', 60);
  const first = revision('a');
  assert.ok(first);
  assert.equal(revision('b'), undefined);
  await set('a', 90);
  const edited = revision('a');
  assert.notEqual(first, edited);
  await assert.rejects(set('missing', 45), { status: 400 });
  assert.equal(revision('a'), edited);
  await set('b', 45);
  const moved = revision('a');
  assert.ok(moved && moved !== edited);
  const second = revision('b');
  assert.ok(second);
  await saveDemo(db, 'admin', { enabled: false });
  assert.notEqual(revision('b'), second);
  assert.deepEqual(db.values.get('users/a'), { nama: 'a', loanDemoRevision: moved });
  assert.deepEqual(db.values.get('users/c'), { nama: 'c' });
});

test('memindahkan demo tidak membuat ulang profil lama yang sudah dihapus', async () => {
  const db = library();
  await enableDemo(db, 'a');
  db.values.delete('users/a');
  await enableDemo(db, 'b');
  assert.equal(db.values.has('users/a'), false);
  assert.ok(db.values.get('users/b').loanDemoRevision);
});
