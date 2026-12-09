import { applicationDefault, initializeApp } from 'firebase-admin/app';
import { getAuth } from 'firebase-admin/auth';
import { getFirestore } from 'firebase-admin/firestore';
import { configuredApiQris } from './apiqris.js';
import { createApiHandler } from './http-api.js';
import { settleOverdueLoans } from './library.js';
import { createLocalApp } from './local-app.js';
import { localMediaDirectory, localPages, localPageSaver } from './media.js';
import { publishBookPdf } from './publish.js';

const projectId = process.env.FIREBASE_PROJECT_ID;
if (!projectId) throw new Error('Set FIREBASE_PROJECT_ID in functions/.env.local.');
if (!process.env.GOOGLE_APPLICATION_CREDENTIALS && !process.env.FIRESTORE_EMULATOR_HOST) {
  throw new Error('Set GOOGLE_APPLICATION_CREDENTIALS to the Firebase service account JSON path.');
}
const port = Number(process.env.EPUSTAKA_PORT || 8787);
if (!Number.isInteger(port) || port < 1024 || port > 65535) throw new Error('Invalid EPUSTAKA_PORT.');

const firebase = initializeApp({ projectId, credential: applicationDefault() });
const db = getFirestore(firebase);
const payments = configuredApiQris(db, process.env.APIQRIS_API_KEY, process.env.APIQRIS_WEBHOOK_SECRET);
const mediaDir = localMediaDirectory();
const savePage = localPageSaver(mediaDir);
const app = createLocalApp(createApiHandler({
  db, verifyIdToken: token => getAuth(firebase).verifyIdToken(token),
  openPage: localPages(mediaDir),
  publishBook: (bookId, pdfBuffer) => publishBookPdf({ db, savePage, bookId, pdfBuffer }),
  createPayments: () => payments, webhookPath: '/webhook/apiqris'
}));

export const server = app.listen(port, '127.0.0.1', () => console.log(
  `E-Pustaka http://127.0.0.1:${port} · QRIS ${payments.mode}`
));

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
