// Skrip CLI utilitas Firebase Admin untuk memberi peran admin (custom claim) atau memigrasikan pinjaman lama ke secure reader.
// Terhubung langsung ke Firebase Auth dan Firestore koleksi loans lewat kredensial Application Default.
import { applicationDefault, initializeApp } from 'firebase-admin/app';
import { getAuth } from 'firebase-admin/auth';
import { getFirestore } from 'firebase-admin/firestore';

const [projectId, command, id] = process.argv.slice(2);
if (!projectId || !id || !['grant-admin', 'trust-existing-loan'].includes(command)) {
  throw new Error('Usage: node scripts/configure-access.js PROJECT grant-admin|trust-existing-loan UID_OR_LOAN_ID');
}
const app = initializeApp({ projectId, credential: applicationDefault() });
// Berikan custom claim admin: true ke akun pengguna atau tandai pinjaman aktif lama agar kompatibel dengan SecureReaderActivity.
if (command === 'grant-admin') {
  const auth = getAuth(app);
  const user = await auth.getUser(id);
  await auth.setCustomUserClaims(id, { ...user.customClaims, admin: true });
  console.log('Admin role assigned. Sign in again to refresh the token.');
} else {
  const db = getFirestore(app);
  const ref = db.collection('loans').doc(id);
  await db.runTransaction(async tx => {
    const loan = await tx.get(ref);
    if (!loan.exists || !['aktif', 'diperpanjang'].includes(loan.get('status')) ||
        loan.get('tanggalJatuhTempo') <= Date.now()) throw new Error('Expected an active legacy loan.');
    tx.update(ref, { secureReader: true });
  });
  console.log('Verified legacy loan migrated.');
}
