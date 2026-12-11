import express from 'express';

export function createLocalApp(handler) {
  const app = express();
  app.disable('x-powered-by');
  app.get('/health', (_req, res) => res.set('Cache-Control', 'no-store').json({ ok: true }));
  app.use('/admin/books', express.raw({ type: 'application/pdf', limit: '30mb' }));
  app.use('/plus/order', express.raw({ type: 'image/jpeg', limit: '5mb' }));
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
