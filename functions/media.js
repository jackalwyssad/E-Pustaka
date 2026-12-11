// Adapter baca/tulis halaman buku dan foto bukti bayar untuk penyimpanan lokal, Firebase Cloud Storage, dan S3 (Backblaze B2 / R2).
// Dipakai oleh index.js, local-server.js, scripts/publish-book.js, dan scripts/sync-local-to-s3.js.
import { createHash, createHmac } from 'node:crypto';
import { createReadStream } from 'node:fs';
import { copyFile, mkdir, readFile, realpath, stat, writeFile } from 'node:fs/promises';
import { dirname, isAbsolute, relative, resolve, sep } from 'node:path';
import { Readable } from 'node:stream';
import { fileURLToPath } from 'node:url';

// Pola key yang diizinkan untuk halaman baca, upload media buku, dan foto bukti bayar.
const PAGE_READ_KEY = /^books\/[\w-]{1,120}\/[\w-]{1,100}\/[1-9][0-9]{0,5}\.jpg$/;
const PAGE_WRITE_KEY = /^books\/[\w-]{1,120}\/[\w-]{1,100}\/(?:original\.pdf|[1-9][0-9]{0,5}\.jpg)$/;
const PROOF_KEY = /^proofs\/ep-[\da-f-]{36}\/[\w-]{1,100}\.jpg$/;
const EMPTY_SHA256 = 'e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855';

export function localMediaDirectory() {
  return process.env.LOCAL_BOOK_MEDIA_DIR
    ? resolve(process.env.LOCAL_BOOK_MEDIA_DIR)
    : fileURLToPath(new URL('./.private-media/', import.meta.url));
}

// Baca halaman buku dari disk lokal sambil memeriksa realpath agar aman dari path traversal.
export function localPages(directory) {
  const root = resolve(directory);
  return async key => {
    if (!PAGE_READ_KEY.test(key)) return null;
    try {
      const base = await realpath(root);
      const file = await realpath(resolve(base, key));
      const child = relative(base, file);
      if (!child || child === '..' || child.startsWith('..' + sep) || isAbsolute(child)) return null;
      if (!(await stat(file)).isFile()) return null;
      return () => createReadStream(file);
    } catch (error) {
      if (error.code === 'ENOENT' || error.code === 'ENOTDIR') return null;
      throw error;
    }
  };
}

// Baca halaman buku dari bucket privat Firebase Cloud Storage.
export function cloudPages(storage) {
  return async key => {
    const bucket = process.env.PRIVATE_BOOK_BUCKET;
    if (!bucket) throw Object.assign(new Error('Penyimpanan pembaca belum terhubung.'), { status: 503 });
    const file = storage.bucket(bucket).file(key);
    const [exists] = await file.exists();
    return exists ? () => file.createReadStream() : null;
  };
}

// Salin berkas PDF atau gambar halaman ke folder lokal dengan validasi lokasi target.
export function localPageSaver(directory) {
  const root = resolve(directory);
  return async (key, sourcePath) => {
    if (!PAGE_WRITE_KEY.test(key)) {
      throw Object.assign(new Error('Lokasi media tidak valid.'), { status: 400 });
    }
    const target = resolve(root, key);
    const rel = relative(root, target);
    if (!rel || rel === '..' || rel.startsWith('..' + sep) || isAbsolute(rel)) {
      throw Object.assign(new Error('Lokasi media tidak valid.'), { status: 400 });
    }
    await mkdir(dirname(target), { recursive: true });
    await copyFile(sourcePath, target);
  };
}

// Unggah berkas PDF atau gambar halaman ke bucket privat Firebase Cloud Storage.
export function cloudPageSaver(storage) {
  return async (key, sourcePath, contentType) => {
    const bucket = process.env.PRIVATE_BOOK_BUCKET;
    if (!bucket) throw Object.assign(new Error('Penyimpanan pembaca belum terhubung.'), { status: 503 });
    await storage.bucket(bucket).upload(sourcePath, {
      destination: key,
      metadata: { contentType, cacheControl: 'private, no-store' }
    });
  };
}

// Baca dan validasi konfigurasi S3/Backblaze B2 dari variabel lingkungan; kembalikan null jika semuanya kosong.
export function s3ConfigFromEnv(env = process.env) {
  const rawEndpoint = (env.S3_ENDPOINT || '').trim();
  const bucket = (env.S3_BUCKET || '').trim();
  const accessKeyId = (env.S3_ACCESS_KEY_ID || '').trim();
  const secretAccessKey = (env.S3_SECRET_ACCESS_KEY || '').trim();
  const explicitRegion = (env.S3_REGION || '').trim();

  if (!rawEndpoint && !bucket && !accessKeyId && !secretAccessKey) return null;
  if (!rawEndpoint || !bucket || !accessKeyId || !secretAccessKey) {
    throw new Error(
      'Konfigurasi S3 tidak lengkap. Isi S3_ENDPOINT, S3_BUCKET, S3_ACCESS_KEY_ID, dan S3_SECRET_ACCESS_KEY.'
    );
  }

  const normalized = /^https?:\/\//i.test(rawEndpoint) ? rawEndpoint : `https://${rawEndpoint}`;
  const parsed = new URL(normalized.replace(/\/+$/, ''));
  if (parsed.protocol !== 'https:' && parsed.protocol !== 'http:') {
    throw new Error('S3_ENDPOINT harus berupa URL HTTP/HTTPS yang valid.');
  }
  const region = explicitRegion || inferS3Region(parsed.hostname);
  return {
    endpoint: parsed.origin,
    region,
    bucket,
    accessKeyId,
    secretAccessKey
  };
}

// Tebak region otomatis dari hostname Backblaze B2 atau Cloudflare R2 jika S3_REGION tidak diisi.
function inferS3Region(hostname) {
  const b2 = /^s3\.([a-z0-9-]+)\.backblazeb2\.com$/i.exec(hostname);
  if (b2) return b2[1].toLowerCase();
  if (/\.r2\.cloudflarestorage\.com$/i.test(hostname)) return 'auto';
  return 'us-east-1';
}

function encodeRfc3986(value) {
  return encodeURIComponent(value).replace(/[!'()*]/g, ch => '%' + ch.charCodeAt(0).toString(16).toUpperCase());
}

function sha256Hex(data) {
  return createHash('sha256').update(data).digest('hex');
}

function hmac(key, value) {
  return createHmac('sha256', key).update(value).digest();
}

// Hitung tanda tangan AWS Signature Version 4 (AWS4-HMAC-SHA256) untuk request GET/PUT ke S3 atau Backblaze B2 tanpa SDK tambahan.
export function signS3Request({
  method,
  endpoint,
  region,
  bucket,
  key,
  accessKeyId,
  secretAccessKey,
  body,
  contentType,
  cacheControl,
  now = new Date()
}) {
  const base = new URL(endpoint);
  const encodedPath = '/' + [bucket, ...key.split('/')].map(encodeRfc3986).join('/');
  const url = `${base.origin}${encodedPath}`;
  const amzDate = now.toISOString().replace(/[:-]|\.\d{3}/g, '');
  const dateStamp = amzDate.slice(0, 8);
  const payloadHash = body && body.length > 0 ? sha256Hex(body) : EMPTY_SHA256;

  const canonicalHeaders =
    `host:${base.host}\n` +
    `x-amz-content-sha256:${payloadHash}\n` +
    `x-amz-date:${amzDate}\n`;
  const signedHeaders = 'host;x-amz-content-sha256;x-amz-date';
  const canonicalRequest = [
    method,
    encodedPath,
    '',
    canonicalHeaders,
    signedHeaders,
    payloadHash
  ].join('\n');

  const scope = `${dateStamp}/${region}/s3/aws4_request`;
  const stringToSign = [
    'AWS4-HMAC-SHA256',
    amzDate,
    scope,
    sha256Hex(canonicalRequest)
  ].join('\n');

  const kDate = hmac('AWS4' + secretAccessKey, dateStamp);
  const kRegion = hmac(kDate, region);
  const kService = hmac(kRegion, 's3');
  const kSigning = hmac(kService, 'aws4_request');
  const signature = createHmac('sha256', kSigning).update(stringToSign).digest('hex');

  const headers = {
    'x-amz-content-sha256': payloadHash,
    'x-amz-date': amzDate,
    Authorization: `AWS4-HMAC-SHA256 Credential=${accessKeyId}/${scope}, SignedHeaders=${signedHeaders}, Signature=${signature}`
  };
  if (contentType) headers['Content-Type'] = contentType;
  if (cacheControl) headers['Cache-Control'] = cacheControl;

  return { url, headers };
}

// Ambil gambar halaman buku dari bucket S3 privat menggunakan request bertanda tangan AWS SigV4.
export function s3Pages(config, request = fetch) {
  return async key => {
    if (!PAGE_READ_KEY.test(key)) return null;
    const { url, headers } = signS3Request({ ...config, method: 'GET', key });
    const response = await request(url, {
      method: 'GET',
      headers,
      redirect: 'error',
      signal: AbortSignal.timeout(15_000)
    });
    if (response.status === 404) {
      await response.body?.cancel?.().catch(() => {});
      return null;
    }
    if (!response.ok) {
      await response.body?.cancel?.().catch(() => {});
      throw Object.assign(new Error(`Gagal mengambil halaman dari penyimpanan privat (${response.status}).`), {
        status: 503
      });
    }
    const bytes = Buffer.from(await response.arrayBuffer());
    return () => Readable.from([bytes]);
  };
}

// Unggah berkas halaman atau PDF asli ke bucket S3 privat dengan cache-control private, no-store.
export function s3PageSaver(config, request = fetch) {
  return async (key, sourcePath, contentType) => {
    if (!PAGE_WRITE_KEY.test(key)) {
      throw Object.assign(new Error('Lokasi media tidak valid.'), { status: 400 });
    }
    const body = await readFile(sourcePath);
    const { url, headers } = signS3Request({
      ...config,
      method: 'PUT',
      key,
      body,
      contentType: contentType || 'application/octet-stream',
      cacheControl: 'private, no-store'
    });
    const response = await request(url, {
      method: 'PUT',
      headers,
      body,
      redirect: 'error',
      signal: AbortSignal.timeout(60_000)
    });
    if (!response.ok) {
      const detail = (await response.text().catch(() => '')).slice(0, 200);
      throw Object.assign(
        new Error(`Gagal menyimpan media ke penyimpanan privat (${response.status}): ${detail}`.trim()),
        { status: 503 }
      );
    }
  };
}

// Baca foto bukti pembayaran JPEG dari direktori lokal dengan validasi key dan realpath.
export function localProofReader(directory) {
  const root = resolve(directory);
  return async key => {
    if (!PROOF_KEY.test(key || '')) return null;
    try {
      const base = await realpath(root);
      const file = await realpath(resolve(base, key));
      const child = relative(base, file);
      if (!child || child === '..' || child.startsWith('..' + sep) || isAbsolute(child)) return null;
      if (!(await stat(file)).isFile()) return null;
      return () => createReadStream(file);
    } catch (error) {
      if (error.code === 'ENOENT' || error.code === 'ENOTDIR') return null;
      throw error;
    }
  };
}

// Simpan buffer foto bukti pembayaran JPEG ke direktori lokal.
export function localProofSaver(directory) {
  const root = resolve(directory);
  return async (key, buffer) => {
    if (!PROOF_KEY.test(key || '')) {
      throw Object.assign(new Error('Lokasi bukti pembayaran tidak valid.'), { status: 400 });
    }
    const target = resolve(root, key);
    const rel = relative(root, target);
    if (!rel || rel === '..' || rel.startsWith('..' + sep) || isAbsolute(rel)) {
      throw Object.assign(new Error('Lokasi bukti pembayaran tidak valid.'), { status: 400 });
    }
    await mkdir(dirname(target), { recursive: true });
    await writeFile(target, buffer);
  };
}

// Baca dan simpan foto bukti pembayaran di bucket privat Firebase Cloud Storage.
export function cloudProofReader(storage) {
  return async key => {
    if (!PROOF_KEY.test(key || '')) return null;
    const bucket = process.env.PRIVATE_BOOK_BUCKET;
    if (!bucket) throw Object.assign(new Error('Penyimpanan bukti belum terhubung.'), { status: 503 });
    const file = storage.bucket(bucket).file(key);
    const [exists] = await file.exists();
    return exists ? () => file.createReadStream() : null;
  };
}

export function cloudProofSaver(storage) {
  return async (key, buffer) => {
    if (!PROOF_KEY.test(key || '')) {
      throw Object.assign(new Error('Lokasi bukti pembayaran tidak valid.'), { status: 400 });
    }
    const bucket = process.env.PRIVATE_BOOK_BUCKET;
    if (!bucket) throw Object.assign(new Error('Penyimpanan bukti belum terhubung.'), { status: 503 });
    await storage.bucket(bucket).file(key).save(buffer, {
      contentType: 'image/jpeg',
      metadata: { cacheControl: 'private, no-store' }
    });
  };
}

// Ambil foto bukti pembayaran JPEG dari bucket S3 privat lewat request bertanda tangan SigV4.
export function s3ProofReader(config, request = fetch) {
  return async key => {
    if (!PROOF_KEY.test(key || '')) return null;
    const { url, headers } = signS3Request({ ...config, method: 'GET', key });
    const response = await request(url, {
      method: 'GET',
      headers,
      redirect: 'error',
      signal: AbortSignal.timeout(15_000)
    });
    if (response.status === 404) {
      await response.body?.cancel?.().catch(() => {});
      return null;
    }
    if (!response.ok) {
      await response.body?.cancel?.().catch(() => {});
      throw Object.assign(new Error(`Gagal memuat bukti pembayaran (${response.status}).`), { status: 503 });
    }
    const bytes = Buffer.from(await response.arrayBuffer());
    return () => Readable.from([bytes]);
  };
}

// Simpan buffer foto bukti pembayaran JPEG ke bucket S3 privat lewat PUT bertanda tangan SigV4.
export function s3ProofSaver(config, request = fetch) {
  return async (key, buffer) => {
    if (!PROOF_KEY.test(key || '')) {
      throw Object.assign(new Error('Lokasi bukti pembayaran tidak valid.'), { status: 400 });
    }
    const { url, headers } = signS3Request({
      ...config,
      method: 'PUT',
      key,
      body: buffer,
      contentType: 'image/jpeg',
      cacheControl: 'private, no-store'
    });
    const response = await request(url, {
      method: 'PUT',
      headers,
      body: buffer,
      redirect: 'error',
      signal: AbortSignal.timeout(30_000)
    });
    if (!response.ok) {
      const detail = (await response.text().catch(() => '')).slice(0, 200);
      throw Object.assign(
        new Error(`Gagal menyimpan bukti pembayaran (${response.status}): ${detail}`.trim()),
        { status: 503 }
      );
    }
  };
}
