export function parseServiceAccountJson(raw) {
  const value = (raw || '').trim();
  if (!value) return null;
  let parsed;
  try {
    const decoded = value.startsWith('{')
      ? value
      : Buffer.from(value, 'base64').toString('utf8');
    parsed = JSON.parse(decoded);
  } catch {
    throw new Error('FIREBASE_SERVICE_ACCOUNT_JSON tidak valid (harus JSON utuh atau Base64 dari JSON).');
  }
  if (!parsed || typeof parsed !== 'object' || !parsed.client_email || !parsed.private_key) {
    throw new Error('FIREBASE_SERVICE_ACCOUNT_JSON tidak memiliki client_email atau private_key.');
  }
  if (typeof parsed.private_key === 'string') {
    parsed.private_key = parsed.private_key.replace(/\\n/g, '\n');
  }
  return parsed;
}
