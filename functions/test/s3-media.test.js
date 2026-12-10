import assert from 'node:assert/strict';
import { mkdtemp, rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { test } from 'node:test';
import { parseServiceAccountJson } from '../firebase-env.js';
import { s3ConfigFromEnv, s3Pages, s3PageSaver, signS3Request } from '../media.js';

const sampleConfig = {
  endpoint: 'https://s3.us-west-004.backblazeb2.com',
  region: 'us-west-004',
  bucket: 'epustaka-books',
  accessKeyId: '004keyid123',
  secretAccessKey: 'K004supersecretkey'
};

test('s3ConfigFromEnv handles empty, partial, Backblaze B2, and Cloudflare R2 configs', () => {
  assert.equal(s3ConfigFromEnv({}), null);
  assert.throws(
    () => s3ConfigFromEnv({ S3_ENDPOINT: 's3.us-west-004.backblazeb2.com', S3_BUCKET: 'only-bucket' }),
    /tidak lengkap/i
  );

  const b2 = s3ConfigFromEnv({
    S3_ENDPOINT: 's3.us-west-004.backblazeb2.com/',
    S3_BUCKET: 'epustaka-books',
    S3_ACCESS_KEY_ID: 'key',
    S3_SECRET_ACCESS_KEY: 'secret'
  });
  assert.equal(b2.endpoint, 'https://s3.us-west-004.backblazeb2.com');
  assert.equal(b2.region, 'us-west-004');

  const r2 = s3ConfigFromEnv({
    S3_ENDPOINT: 'https://acc123.r2.cloudflarestorage.com',
    S3_BUCKET: 'epustaka-books',
    S3_ACCESS_KEY_ID: 'key',
    S3_SECRET_ACCESS_KEY: 'secret'
  });
  assert.equal(r2.region, 'auto');
});

test('signS3Request signs path-style URL with AWS4-HMAC-SHA256 and exact payload hash', () => {
  const signedGet = signS3Request({
    ...sampleConfig,
    method: 'GET',
    key: 'books/book_1/v1/1.jpg',
    now: new Date('2026-12-10T01:02:03.000Z')
  });
  assert.equal(signedGet.url, 'https://s3.us-west-004.backblazeb2.com/epustaka-books/books/book_1/v1/1.jpg');
  assert.equal(signedGet.headers['x-amz-date'], '20261210T010203Z');
  assert.equal(
    signedGet.headers['x-amz-content-sha256'],
    'e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855'
  );
  assert.match(
    signedGet.headers.Authorization,
    /^AWS4-HMAC-SHA256 Credential=004keyid123\/20261210\/us-west-004\/s3\/aws4_request, SignedHeaders=host;x-amz-content-sha256;x-amz-date, Signature=[0-9a-f]{64}$/
  );

  const signedPut = signS3Request({
    ...sampleConfig,
    method: 'PUT',
    key: 'books/book_1/v1/1.jpg',
    body: Buffer.from('hello'),
    contentType: 'image/jpeg',
    cacheControl: 'private, no-store',
    now: new Date('2026-12-10T01:02:03.000Z')
  });
  assert.equal(
    signedPut.headers['x-amz-content-sha256'],
    '2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824'
  );
  assert.equal(signedPut.headers['Content-Type'], 'image/jpeg');
  assert.equal(signedPut.headers['Cache-Control'], 'private, no-store');
});

test('s3Pages enforces JPEG-only keys, streams 200 responses, and returns null on 404', async () => {
  const calls = [];
  const mockFetch = async (url, init) => {
    calls.push({ url, method: init.method, auth: init.headers.Authorization });
    if (url.endsWith('/2.jpg')) return new Response('not found', { status: 404 });
    return new Response(Buffer.from('jpeg-page-bytes'), { status: 200 });
  };

  const openPage = s3Pages(sampleConfig, mockFetch);
  assert.equal(await openPage('books/demo/v1/original.pdf'), null);
  assert.equal(await openPage('books/demo/v1/../1.jpg'), null);
  assert.equal(calls.length, 0);

  const streamFactory = await openPage('books/demo/v1/1.jpg');
  const chunks = [];
  for await (const chunk of streamFactory()) chunks.push(chunk);
  assert.equal(Buffer.concat(chunks).toString(), 'jpeg-page-bytes');

  assert.equal(await openPage('books/demo/v1/2.jpg'), null);
  assert.equal(calls.length, 2);
});

test('s3PageSaver uploads allowed files and rejects invalid keys', async t => {
  const dir = await mkdtemp(join(tmpdir(), 'epustaka-s3-test-'));
  t.after(() => rm(dir, { recursive: true, force: true }));
  const sampleFile = join(dir, '1.jpg');
  await writeFile(sampleFile, 'rendered-page');

  const uploads = [];
  const mockFetch = async (url, init) => {
    uploads.push({
      url,
      method: init.method,
      contentType: init.headers['Content-Type'],
      cacheControl: init.headers['Cache-Control'],
      body: Buffer.from(init.body).toString()
    });
    return new Response('', { status: 200 });
  };

  const savePage = s3PageSaver(sampleConfig, mockFetch);
  await savePage('books/b1/v1/1.jpg', sampleFile, 'image/jpeg');
  assert.equal(uploads.length, 1);
  assert.equal(uploads[0].method, 'PUT');
  assert.equal(uploads[0].url, 'https://s3.us-west-004.backblazeb2.com/epustaka-books/books/b1/v1/1.jpg');
  assert.equal(uploads[0].contentType, 'image/jpeg');
  assert.equal(uploads[0].cacheControl, 'private, no-store');
  assert.equal(uploads[0].body, 'rendered-page');

  await assert.rejects(() => savePage('books/b1/v1/evil.exe', sampleFile, 'application/octet-stream'), { status: 400 });
});

test('parseServiceAccountJson parses raw JSON, Base64 JSON, and rejects malformed values', () => {
  assert.equal(parseServiceAccountJson(''), null);
  const sample = {
    project_id: 'demo-proj',
    client_email: 'svc@demo-proj.iam.gserviceaccount.com',
    private_key: '-----BEGIN PRIVATE KEY-----\\nABC\\n-----END PRIVATE KEY-----\\n'
  };
  const fromRaw = parseServiceAccountJson(JSON.stringify(sample));
  assert.equal(fromRaw.project_id, 'demo-proj');
  assert.equal(fromRaw.private_key, '-----BEGIN PRIVATE KEY-----\nABC\n-----END PRIVATE KEY-----\n');

  const fromBase64 = parseServiceAccountJson(Buffer.from(JSON.stringify(sample)).toString('base64'));
  assert.equal(fromBase64.client_email, sample.client_email);

  assert.throws(() => parseServiceAccountJson('not-json'), /tidak valid/i);
  assert.throws(() => parseServiceAccountJson('{}'), /client_email/i);
});
