import { isAuthenticated } from './lib/session.js';
import { sendJson } from './lib/http.js';

export default function handler(request, response) {
  if (request.method !== 'GET') {
    response.setHeader('Allow', 'GET');
    sendJson(response, 405, { error: 'method_not_allowed' });
    return;
  }
  sendJson(response, 200, { authenticated: isAuthenticated(request) });
}
