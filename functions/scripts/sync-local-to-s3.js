// Skrip CLI migrasi berkas media buku (original.pdf dan <halaman>.jpg) dari folder lokal ke bucket S3 / Backblaze B2.
// Memakai localMediaDirectory, s3ConfigFromEnv, dan s3PageSaver dari media.js.
import { readdir } from 'node:fs/promises';
import { join, relative } from 'node:path';
import { localMediaDirectory, s3ConfigFromEnv, s3PageSaver } from '../media.js';

const config = s3ConfigFromEnv();
if (!config) {
  throw new Error('Isi S3_ENDPOINT, S3_BUCKET, S3_ACCESS_KEY_ID, dan S3_SECRET_ACCESS_KEY terlebih dahulu.');
}

const root = localMediaDirectory();
const booksDir = join(root, 'books');
const savePage = s3PageSaver(config);

// Telusuri folder books lokal secara rekursif untuk mengumpulkan original.pdf dan gambar halaman yang valid.
async function collectFiles(dir) {
  let entries;
  try {
    entries = await readdir(dir, { withFileTypes: true });
  } catch (error) {
    if (error.code === 'ENOENT') return [];
    throw error;
  }
  const files = [];
  for (const entry of entries) {
    const full = join(dir, entry.name);
    if (entry.isDirectory()) {
      files.push(...await collectFiles(full));
    } else if (entry.isFile() && /^(?:original\.pdf|[1-9][0-9]{0,5}\.jpg)$/.test(entry.name)) {
      files.push(full);
    }
  }
  return files;
}

const files = await collectFiles(booksDir);
if (files.length === 0) {
  console.log('Tidak ada file media lokal di', booksDir);
  process.exit(0);
}

// Unggah berkas secara paralel 4 file per batch sambil menampilkan progres di konsol.
console.log(`Mengunggah ${files.length} berkas ke bucket ${config.bucket} (${config.endpoint})...`);
let uploaded = 0;
for (let i = 0; i < files.length; i += 4) {
  const batch = files.slice(i, i + 4);
  await Promise.all(batch.map(async file => {
    const key = relative(root, file).replace(/\\/g, '/');
    const contentType = key.endsWith('.pdf') ? 'application/pdf' : 'image/jpeg';
    await savePage(key, file, contentType);
    uploaded += 1;
  }));
  console.log(`Progress: ${uploaded}/${files.length}`);
}
console.log(`Selesai mengunggah ${uploaded} berkas ke ${config.bucket}.`);
