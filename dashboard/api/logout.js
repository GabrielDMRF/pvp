import { expiredCookie, isAllowedOrigin } from './lib/session.js';
import { sendJson } from './lib/http.js';

export default function handler(request, response) {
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
  response.setHeader('Set-Cookie', expiredCookie());
  sendJson(response, 200, { authenticated: false });
}
