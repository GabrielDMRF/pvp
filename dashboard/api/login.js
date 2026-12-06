import { configuration, createSession, isAllowedOrigin, safeEqual, sessionCookie } from './lib/session.js';
import { readJson, sendJson } from './lib/http.js';

const attempts = new Map();

export default async function handler(request, response) {
  response.setHeader('Cache-Control', 'no-store');
  if (request.method !== 'POST') {
    response.setHeader('Allow', 'POST');
    sendJson(response, 405, { error: 'method_not_allowed' });
    return;
  }
  if (!isAllowedOrigin(request.headers.origin)) {
    sendJson(response, 403, { error: 'origin_not_allowed' });
    return;
  }
  const address = (request.headers['x-forwarded-for'] || 'unknown').split(',')[0].trim();
  if (!allowAttempt(address)) {
    sendJson(response, 429, { error: 'rate_limit_exceeded' });
    return;
  }
  try {
    const { password, secret } = configuration();
    const body = await readJson(request, 2048);
    if (typeof body.password !== 'string' || !safeEqual(body.password, password)) {
      sendJson(response, 401, { error: 'invalid_credentials' });
      return;
    }
    response.setHeader('Set-Cookie', sessionCookie(createSession(secret)));
    sendJson(response, 200, { authenticated: true });
  } catch (error) {
    const configurationError = error.message.includes('must be configured securely');
    sendJson(response, configurationError ? 503 : error.statusCode || 400, {
      error: configurationError ? 'dashboard_not_configured'
        : error.message === 'request_too_large' ? 'request_too_large' : 'invalid_request'
    });
  }
}

function allowAttempt(address) {
  const now = Date.now();
  const window = attempts.get(address);
  if (!window || now - window.startedAt >= 10 * 60 * 1000) {
    if (attempts.size >= 2048) {
      for (const [key, value] of attempts) {
        if (now - value.startedAt >= 10 * 60 * 1000) attempts.delete(key);
      }
      if (attempts.size >= 2048 && !attempts.has(address)) return false;
    }
    attempts.set(address, { startedAt: now, count: 1 });
    return true;
  }
  if (window.count >= 8) return false;
  window.count++;
  return true;
}
