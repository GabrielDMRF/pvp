import crypto from 'node:crypto';

const COOKIE_NAME = 'practice_dashboard';
const SESSION_SECONDS = 8 * 60 * 60;

export function configuration() {
  const password = process.env.PANEL_PASSWORD;
  const secret = process.env.PANEL_SESSION_SECRET;
  if (!password || password.length < 16 || !secret || secret.length < 32) {
    throw new Error('PANEL_PASSWORD and PANEL_SESSION_SECRET must be configured securely');
  }
  return { password, secret };
}

export function safeEqual(first, second) {
  const firstHash = crypto.createHash('sha256').update(String(first)).digest();
  const secondHash = crypto.createHash('sha256').update(String(second)).digest();
  return crypto.timingSafeEqual(firstHash, secondHash);
}

export function isAllowedOrigin(origin) {
  if (!origin) return false;
  const allowed = new Set();
  if (process.env.PANEL_ORIGIN) {
    process.env.PANEL_ORIGIN.split(',').forEach((value) => allowed.add(value.trim()));
  }
  if (process.env.VERCEL_URL) allowed.add(`https://${process.env.VERCEL_URL}`);
  if (process.env.NODE_ENV !== 'production') {
    allowed.add('http://localhost:3000');
    allowed.add('http://127.0.0.1:3000');
  }
  return allowed.has(origin);
}

export function createSession(secret) {
  const payload = Buffer.from(JSON.stringify({
    expiresAt: Date.now() + SESSION_SECONDS * 1000,
    nonce: crypto.randomBytes(16).toString('base64url')
  })).toString('base64url');
  const signature = sign(payload, secret);
  return `${payload}.${signature}`;
}

export function isAuthenticated(request) {
  let secret;
  try {
    ({ secret } = configuration());
  } catch {
    return false;
  }
  const cookieHeader = request.headers.cookie || '';
  const cookie = cookieHeader.split(';').map((part) => part.trim())
    .find((part) => part.startsWith(`${COOKIE_NAME}=`));
  if (!cookie) return false;
  const value = cookie.slice(COOKIE_NAME.length + 1);
  if (value.length > 512) return false;
  const separator = value.lastIndexOf('.');
  if (separator <= 0) return false;
  const payload = value.slice(0, separator);
  const suppliedSignature = value.slice(separator + 1);
  if (!safeEqual(sign(payload, secret), suppliedSignature)) return false;
  try {
    const data = JSON.parse(Buffer.from(payload, 'base64url').toString('utf8'));
    return Number.isSafeInteger(data.expiresAt) && data.expiresAt > Date.now();
  } catch {
    return false;
  }
}

export function sessionCookie(session) {
  const secure = process.env.NODE_ENV === 'production' ? '; Secure' : '';
  return `${COOKIE_NAME}=${session}; Path=/; Max-Age=${SESSION_SECONDS}; HttpOnly; SameSite=Strict${secure}`;
}

export function expiredCookie() {
  const secure = process.env.NODE_ENV === 'production' ? '; Secure' : '';
  return `${COOKIE_NAME}=; Path=/; Max-Age=0; HttpOnly; SameSite=Strict${secure}`;
}

function sign(payload, secret) {
  return crypto.createHmac('sha256', secret).update(payload).digest('base64url');
}
