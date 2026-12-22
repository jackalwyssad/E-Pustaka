// Entry point server Node/Express standalone untuk pengembangan lokal maupun deploy di Render.
// Menghubungkan firebase-env.js, apiqris.js, media.js (S3/Backblaze B2 atau lokal), publish.js, http-api.js, local-app.js, dan library.js.
import { applicationDefault, cert, initializeApp } from 'firebase-admin/app';
import { getAuth } from 'firebase-admin/auth';
import { getFirestore } from 'firebase-admin/firestore';
import { configuredApiQris } from './apiqris.js';
import { parseServiceAccountJson } from './firebase-env.js';
import { createApiHandler } from './http-api.js';
import { watchLibrary } from './library-scheduler.js';
import { settleOverdueLoans } from './library.js';
import { createLocalApp } from './local-app.js';
import {
  localMediaDirectory, localPages, localPageSaver, localProofReader, localProofSaver,
  s3ConfigFromEnv, s3Pages, s3PageSaver, s3ProofReader, s3ProofSaver
} from './media.js';
import { publishBookPdf } from './publish.js';

const serviceAccount = parseServiceAccountJson(process.env.FIREBASE_SERVICE_ACCOUNT_JSON);
const projectId = (process.env.FIREBASE_PROJECT_ID || serviceAccount?.project_id || '').trim();
if (!projectId) throw new Error('Set FIREBASE_PROJECT_ID in environment or functions/.env.local.');
if (!serviceAccount && !process.env.GOOGLE_APPLICATION_CREDENTIALS && !process.env.FIRESTORE_EMULATOR_HOST) {
  throw new Error('Set FIREBASE_SERVICE_ACCOUNT_JSON or GOOGLE_APPLICATION_CREDENTIALS.');
}
const port = Number(process.env.PORT || process.env.EPUSTAKA_PORT || 8787);
if (!Number.isInteger(port) || port < 1 || port > 65535) throw new Error('Invalid PORT / EPUSTAKA_PORT.');
const host = (process.env.EPUSTAKA_HOST || (process.env.PORT ? '0.0.0.0' : '127.0.0.1')).trim();

const credential = serviceAccount ? cert(serviceAccount) : applicationDefault();
const firebase = initializeApp({ projectId, credential });
const db = getFirestore(firebase);
const payments = configuredApiQris(db, process.env.APIQRIS_API_KEY, process.env.APIQRIS_WEBHOOK_SECRET);
// Pilih adapter penyimpanan privat: pakai S3/Backblaze B2 jika env S3 diisi, atau folder lokal .private-media.
const s3Config = s3ConfigFromEnv();
const mediaDir = s3Config ? null : localMediaDirectory();
const openPage = s3Config ? s3Pages(s3Config) : localPages(mediaDir);
const savePage = s3Config ? s3PageSaver(s3Config) : localPageSaver(mediaDir);
const openProof = s3Config ? s3ProofReader(s3Config) : localProofReader(mediaDir);
const saveProof = s3Config ? s3ProofSaver(s3Config) : localProofSaver(mediaDir);
const app = createLocalApp(createApiHandler({
  db, auth: getAuth(firebase), verifyIdToken: token => getAuth(firebase).verifyIdToken(token),
  openPage, openProof, saveProof,
  publishBook: (bookId, pdfBuffer) => publishBookPdf({ db, savePage, bookId, pdfBuffer }),
  createPayments: () => payments, webhookPath: '/webhook/apiqris'
}));

const storageLabel = s3Config ? `S3 (${s3Config.bucket})` : 'local';
export const server = app.listen(port, host, () => console.log(
  `E-Pustaka http://${host}:${port} · QRIS ${payments.mode} · media ${storageLabel}`
));

const library = watchLibrary(db);
app.locals.libraryReady = library.ready;
server.once('close', library.stop);

// Cadangan jika listener terputus. Sinkronisasi berkala tiap 5 menit untuk mengecek order QRIS pending dan mengembalikan pinjaman lewat jatuh tempo.
let refreshing = false;
setInterval(async () => {
  if (refreshing) return;
  refreshing = true;
  try {
    await Promise.all([payments.refreshPending(), settleOverdueLoans(db)]);
  } catch (error) {
    console.error('Gagal sinkronisasi E-Pustaka:', error.code || error.message);
  } finally {
    refreshing = false;
  }
}, 5 * 60_000).unref();
