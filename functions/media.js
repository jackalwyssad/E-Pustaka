import { createReadStream } from 'node:fs';
import { copyFile, mkdir, realpath, stat } from 'node:fs/promises';
import { dirname, isAbsolute, relative, resolve, sep } from 'node:path';
import { fileURLToPath } from 'node:url';

export function localMediaDirectory() {
  return process.env.LOCAL_BOOK_MEDIA_DIR
    ? resolve(process.env.LOCAL_BOOK_MEDIA_DIR)
    : fileURLToPath(new URL('./.private-media/', import.meta.url));
}

export function localPages(directory) {
  const root = resolve(directory);
  return async key => {
    if (!/^books\/[\w-]{1,120}\/[\w-]{1,100}\/[1-9][0-9]{0,5}\.jpg$/.test(key)) return null;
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

export function cloudPages(storage) {
  return async key => {
    const bucket = process.env.PRIVATE_BOOK_BUCKET;
    if (!bucket) throw Object.assign(new Error('Penyimpanan pembaca belum terhubung.'), { status: 503 });
    const file = storage.bucket(bucket).file(key);
    const [exists] = await file.exists();
    return exists ? () => file.createReadStream() : null;
  };
}

export function localPageSaver(directory) {
  const root = resolve(directory);
  return async (key, sourcePath) => {
    if (!/^books\/[\w-]{1,120}\/[\w-]{1,100}\/(?:original\.pdf|[1-9][0-9]{0,5}\.jpg)$/.test(key)) {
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
