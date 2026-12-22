// Pembungkus aplikasi Express untuk menjalankan handler http-api.js di server standalone (lokal atau Render).
// Mengatur endpoint /health, parser body biner (PDF/JPEG), dan penyimpanan req.rawBody untuk verifikasi signature webhook.
import express from 'express';

// Rakit instance Express dengan batas ukuran payload berbeda per tipe konten dan error handler ringkas.
export function createLocalApp(handler) {
  const app = express();
  app.disable('x-powered-by');
  app.get('/health', (_req, res) => {
    res.set('X-Library-Features', 'loan-demo, live-durations, reading-streak, catalog-v2, stock-reservations, queue-recovery');
    res.set('X-Library-Scheduler', app.locals.libraryReady?.() ? 'ready' : 'starting');
    res.set('Cache-Control', 'no-store').json({ ok: true });
  });
  app.use('/admin/books', express.raw({ type: 'application/pdf', limit: '30mb' }));
  app.use('/plus/order', express.raw({ type: 'image/jpeg', limit: '5mb' }));
  // Simpan buffer mentah JSON ke req.rawBody supaya validasi HMAC webhook APIQris cocok dengan body asli.
  app.use(express.json({
    limit: '32kb',
    verify(req, _res, raw) { req.rawBody = raw; }
  }));
  app.use(handler);
  app.use((error, _req, res, next) => {
    if (res.headersSent) return next(error);
    if (error.status === 400 || error.status === 413) return res.sendStatus(error.status);
    return res.sendStatus(503);
  });
  return app;
}
