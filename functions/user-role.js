// Klaim Firebase menentukan akses. Kolom role pada profil hanya untuk tampilan.
export async function changeRole(db, auth, actor, input) {
  const fail = (message, status) => { throw Object.assign(new Error(message), { status }); };
  if (!auth || actor?.admin !== true) fail('Fitur ini hanya tersedia untuk admin.', 403);
  const { uid, role } = input || {};
  if (typeof uid !== 'string' || !/^[\w-]{1,120}$/.test(uid) || !['member', 'admin'].includes(role)) {
    fail('Peran tidak valid.', 400);
  }
  if (uid === actor.uid) fail('Tidak dapat mengubah peran sendiri.', 409);
  const admin = await auth.getUser(actor.uid);
  if (admin.disabled || admin.customClaims?.admin !== true) fail('Akses admin sudah berubah.', 403);
  const profile = db.collection('users').doc(uid);
  if (!(await profile.get()).exists) fail('Pengguna tidak ditemukan.', 404);
  const target = await auth.getUser(uid);
  if (role === 'admin' && (!target.emailVerified || target.disabled)) {
    fail('Akun tujuan harus aktif dan emailnya terverifikasi.', 409);
  }
  const claims = { ...target.customClaims };
  await auth.setCustomUserClaims(uid, { ...claims, admin: role === 'admin' });
  try {
    await profile.update({ role });
  } catch (error) {
    await auth.setCustomUserClaims(uid, claims);
    throw error;
  }
  return { role };
}
