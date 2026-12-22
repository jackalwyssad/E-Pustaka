// Entry point Firebase Cloud Functions v2 (region asia-southeast2) untuk HTTP API dan jadwal rekonsiliasi.
// Menghubungkan http-api.js, payments.js, apiqris.js, media.js (Firebase Storage), publish.js, dan library.js.
import { getApps, initializeApp } from 'firebase-admin/app';
import { getAuth } from 'firebase-admin/auth';
import { getFirestore } from 'firebase-admin/firestore';
import { getStorage } from 'firebase-admin/storage';
import { defineSecret } from 'firebase-functions/params';
import { onDocumentCreated } from 'firebase-functions/v2/firestore';
import { onRequest } from 'firebase-functions/v2/https';
import { onSchedule } from 'firebase-functions/v2/scheduler';
import { sandboxPayments } from './payments.js';
import { configuredApiQris } from './apiqris.js';
import { createApiHandler } from './http-api.js';
import { cloudPages, cloudPageSaver, cloudProofReader, cloudProofSaver } from './media.js';
import { publishBookPdf } from './publish.js';
import { processLoanDeadline } from './library.js';
import { deliverAlert } from './library-push.js';
import { nextLoanTime } from './library-scheduler.js';
import { LOAN_OPEN, DAY } from './domain.js';

const app = getApps()[0] || initializeApp();
const db = getFirestore(app);
const serverKey = defineSecret('MIDTRANS_SANDBOX_SERVER_KEY');
const apiqrisKey = defineSecret('APIQRIS_API_KEY');
const apiqrisSecret = defineSecret('APIQRIS_WEBHOOK_SECRET');
const region = 'asia-southeast2';
const midtransSecrets = [serverKey];
const apiqrisSecrets = [apiqrisKey, apiqrisSecret];
const midtrans = () => sandboxPayments(db, serverKey.value());
const apiqris = () => configuredApiQris(db, apiqrisKey.value(), apiqrisSecret.value());

// Rakit HTTP handler Cloud Functions dengan storage privat Firebase dan provider pembayaran pilihan.
function handler(createPayments, webhookPath) {
  const storage = getStorage(app);
  const savePage = cloudPageSaver(storage);
  return createApiHandler({
    db, auth: getAuth(app), verifyIdToken: token => getAuth(app).verifyIdToken(token),
    openPage: cloudPages(storage),
    openProof: cloudProofReader(storage),
    saveProof: cloudProofSaver(storage),
    publishBook: (bookId, pdfBuffer) => publishBookPdf({ db, savePage, bookId, pdfBuffer }),
    createPayments, webhookPath
  });
}

// Endpoint HTTP untuk integrasi Midtrans sandbox dan APIQris.
export const epustaka = onRequest(
  { region, secrets: midtransSecrets, maxInstances: 5 },
  handler(midtrans, '/webhook/midtrans')
);
export const epustakaApiQris = onRequest(
  { region, secrets: apiqrisSecrets, maxInstances: 5 },
  handler(apiqris, '/webhook/apiqris')
);

// Cloud Functions tidak menjamin proses selalu hidup. Gunakan trigger untuk pesan dan cron untuk tenggat.
export const sendLibraryAlert = onDocumentCreated({
  region, document: 'libraryAlerts/{alertId}'
}, event => deliverAlert(db, event.data.ref));

async function checkLibrary() {
  const now = Date.now();
  const [loans, alerts] = await Promise.all([
    db.collection('loans').where('status', 'in', LOAN_OPEN)
      .where('tanggalJatuhTempo', '>', 0).where('tanggalJatuhTempo', '<=', now + DAY).get(),
    db.collection('libraryAlerts').where('sendAt', '<=', now).limit(30).get()
  ]);
  for (const loan of loans.docs) {
    if (nextLoanTime(loan.data()) <= now) await processLoanDeadline(db, loan.ref);
  }
  await Promise.all(alerts.docs.map(doc => deliverAlert(db, doc.ref)));
}

function schedule(secrets, createPayments) {
  return onSchedule({ region, secrets, schedule: 'every 5 minutes', maxInstances: 1 }, async () => {
    await Promise.all([createPayments().refreshPending(), checkLibrary()]);
  });
}

export const reconcileQris = schedule(midtransSecrets, midtrans);
export const reconcileApiQris = schedule(apiqrisSecrets, apiqris);
