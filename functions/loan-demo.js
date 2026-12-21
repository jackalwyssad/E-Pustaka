// Satu akun demo per perpustakaan. Pengaturan hanya ditulis melalui API admin.
import { randomUUID } from 'node:crypto';

const defaults = Object.freeze({ enabled: false, userId: '', regularSeconds: 60, quickSeconds: 30 });
const validDuration = value => Number.isInteger(value) && value >= 10 && value <= 3600;
const validUser = value => typeof value === 'string' && /^[\w-]{1,120}$/.test(value);
const settingsRef = db => db.collection('librarySettings').doc('demo');

function normalize(data) {
  if (!data || !validDuration(data.regularSeconds) || !validDuration(data.quickSeconds)) return defaults;
  const userId = validUser(data.userId) ? data.userId : '';
  return {
    enabled: data.enabled === true && Boolean(userId), userId,
    regularSeconds: data.regularSeconds, quickSeconds: data.quickSeconds
  };
}

export async function loadDemo(db, tx = null) {
  const ref = settingsRef(db);
  return normalize((await (tx ? tx.get(ref) : ref.get())).data());
}

export function demoFor(settings, uid) {
  if (!settings.enabled || uid !== settings.userId) return null;
  return { regularSeconds: settings.regularSeconds, quickSeconds: settings.quickSeconds };
}

export async function saveDemo(db, adminId, input) {
  const fail = message => { throw Object.assign(new Error(message), { status: 400 }); };
  if (typeof input?.enabled !== 'boolean') fail('Status mode demo tidak valid.');
  const ref = settingsRef(db);
  return db.runTransaction(async tx => {
    const previous = await loadDemo(db, tx);
    let next;
    if (input.enabled) {
      if (!validUser(input.userId)) fail('Pilih akun demo.');
      if (!validDuration(input.regularSeconds) || !validDuration(input.quickSeconds)) {
        fail('Isi durasi antara 10 dan 3600 detik.');
      }
      if (!(await tx.get(db.collection('users').doc(input.userId))).exists) {
        fail('Akun demo tidak ditemukan.');
      }
      next = normalize(input);
    } else {
      next = { ...previous, enabled: false };
    }
    // Beri tahu akun lama juga ketika demo dinonaktifkan atau dipindahkan.
    // Sinyal dan pengaturan harus terlihat bersama, tanpa menyalin data admin ke profil.
    const users = db.collection('users');
    if (previous.enabled && (!next.enabled || previous.userId !== next.userId)) {
      const oldUser = users.doc(previous.userId);
      if ((await tx.get(oldUser)).exists) tx.update(oldUser, { loanDemoRevision: randomUUID() });
    }
    if (next.enabled) tx.update(users.doc(next.userId), { loanDemoRevision: randomUUID() });
    tx.set(ref, { ...next, updatedBy: adminId, updatedAt: Date.now() });
    return next;
  });
}
