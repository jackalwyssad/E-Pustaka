import { createHash } from 'node:crypto';
import { getMessaging } from 'firebase-admin/messaging';
import { DAY, LOAN_OPEN } from './domain.js';

export async function registerDevice(db, uid, input) {
  const token = input?.token;
  if (input?.uid !== uid || typeof token !== 'string' || !/^[\w:.-]{32,2048}$/.test(token) ||
      typeof input.enabled !== 'boolean') {
    throw Object.assign(new Error('Data perangkat tidak valid.'), { status: 400 });
  }
  // Satu token terikat ke satu akun, walaupun HP dipakai bergantian.
  const ref = db.collection('libraryDevices').doc(createHash('sha256').update(token).digest('hex'));
  if (input.enabled) {
    await ref.set({ uid, token, updatedAt: Date.now() });
  } else {
    await db.runTransaction(async tx => {
      if ((await tx.get(ref)).get('uid') === uid) tx.delete(ref);
    });
  }
  return { ok: true };
}

async function relevant(db, message) {
  const { event, id, uid, dueAt } = message;
  if (event === 'expired' || event === 'returned') return true;
  const queue = event === 'queued' || event === 'available';
  const doc = await db.collection(queue ? 'queue' : 'loans').doc(id).get();
  if (doc.get('userId') !== uid) return false;
  if (queue) return doc.get('status') === (event === 'queued' ? 'menunggu' : 'tersedia');
  return LOAN_OPEN.includes(doc.get('status')) && doc.get('tanggalJatuhTempo') === dueAt && dueAt > Date.now();
}

// Klaim singkat untuk beberapa instance server. Jika proses mati, pesan dapat dikirim ulang.
export async function deliverAlert(db, ref, messaging = getMessaging()) {
  const message = await db.runTransaction(async tx => {
    const doc = await tx.get(ref);
    const now = Date.now();
    if (!doc.exists || doc.get('sendAt') > now) return;
    tx.update(ref, { sendAt: now + 90_000 });
    return doc.data();
  });
  if (!message) return;
  const { event, id, uid, book, type, dueAt, createdAt } = message;
  const ttl = Math.min(createdAt + 60 * 60_000, event === 'due' ? dueAt : Infinity) - Date.now();
  if (ttl <= 0 || !await relevant(db, message)) return ref.delete();
  const snapshot = await db.collection('libraryDevices').where('uid', '==', uid).get();
  const devices = snapshot.docs.filter(doc => doc.get('updatedAt') >= Date.now() - 45 * DAY);
  if (!devices.length) return ref.delete();
  const data = { event, id: event === 'auto' ? message.queueId : id, uid, book, type, dueAt: String(dueAt), createdAt: String(createdAt) };
  // Pesan data diproses layanan Android sehingga UID dan duplikasi tetap diperiksa saat aplikasi tertutup.
  for (let i = 0; i < devices.length; i += 500) {
    const group = devices.slice(i, i + 500);
    const result = await messaging.sendEachForMulticast({
      tokens: group.map(doc => doc.get('token')), data, android: { priority: 'high', ttl }
    });
    let retry = false;
    for (const [index, response] of result.responses.entries()) {
      if (response.success) continue;
      const code = response.error?.code;
      if (['messaging/registration-token-not-registered', 'messaging/invalid-registration-token'].includes(code)) {
        await group[index].ref.delete({ lastUpdateTime: group[index].updateTime });
      } else {
        console.warn('FCM peminjaman gagal', code);
        retry = true;
      }
    }
    if (retry) return; // sendAt akan memicu percobaan berikutnya, ID pesan tetap sama.
  }
  await ref.delete();
}
