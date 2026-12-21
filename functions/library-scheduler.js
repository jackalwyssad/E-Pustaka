import { LOAN_OPEN } from './domain.js';
import { processLoanDeadline, reminderAt } from './library.js';
import { deliverAlert } from './library-push.js';

// Tiap dokumen memiliki timer sendiri. Perubahan tenggat dan pengembalian membatalkan timer lama.
export function watchSchedule(query, nextTime, run, onReady = () => {}) {
  const timers = new Map();
  let unsubscribe;
  let reconnect;
  function clear(id) {
    clearTimeout(timers.get(id));
    timers.delete(id);
  }
  function schedule(doc, at) {
    clear(doc.id);
    if (!Number.isFinite(at) || at <= 0) return;
    const timer = setTimeout(async () => {
      if (timers.get(doc.id) !== timer) return;
      if (Date.now() < at) return schedule(doc, at);
      try {
        await run(doc.ref);
      } catch (error) {
        console.error('Jadwal perpustakaan gagal', error.code || error.name);
        if (timers.get(doc.id) === timer) schedule(doc, Date.now() + 5_000);
      }
      if (timers.get(doc.id) === timer) clear(doc.id);
    }, Math.min(2_147_483_647, Math.max(0, at - Date.now())));
    timer.unref?.();
    timers.set(doc.id, timer);
  }
  function listen() {
    unsubscribe = query.onSnapshot(snapshot => {
      onReady(true);
      for (const { doc, type } of snapshot.docChanges()) {
        if (type === 'removed') clear(doc.id);
        else schedule(doc, nextTime(doc.data()));
      }
    }, error => {
      onReady(false);
      console.error('Pemantauan perpustakaan terputus', error.code || error.name);
      reconnect = setTimeout(listen, 5_000);
    });
  }
  listen();
  return () => {
    unsubscribe?.();
    clearTimeout(reconnect);
    for (const id of timers.keys()) clear(id);
  };
}

export function nextLoanTime(loan) {
  const due = loan.tanggalJatuhTempo;
  if (!(due > 0)) return null;
  return loan.remindedFor === due ? due : Math.max(1, reminderAt(loan));
}

// Railway/Express memulihkan jadwal dari snapshot awal saat restart, tanpa polling setiap detik.
export function watchLibrary(db) {
  let loansReady = false;
  let alertsReady = false;
  const stopLoans = watchSchedule(db.collection('loans').where('status', 'in', LOAN_OPEN),
    nextLoanTime, ref => processLoanDeadline(db, ref), ready => { loansReady = ready; });
  const stopAlerts = watchSchedule(db.collection('libraryAlerts').orderBy('sendAt').limit(30),
    message => message.sendAt, ref => deliverAlert(db, ref), ready => { alertsReady = ready; });
  return {
    ready: () => loansReady && alertsReady,
    stop: () => { stopLoans(); stopAlerts(); }
  };
}
