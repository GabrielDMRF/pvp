import { isAuthenticated, isAllowedOrigin } from './lib/session.js';
import { readJson, sendJson } from './lib/http.js';
import { paperApiToken, paperApiUrl } from './lib/paper.js';

export default async function handler(request, response) {
  response.setHeader('Cache-Control', 'no-store');
  if (!isAuthenticated(request)) {
    sendJson(response, 401, { error: 'unauthorized' });
    return;
  }
  try {
    if (request.method === 'GET') {
      const url = new URL(request.url, 'https://dashboard.invalid');
      if (url.searchParams.get('resource') === 'snapshot') {
        await proxy(request, response, 'GET', '/snapshot');
        return;
      }
      if (url.searchParams.get('resource') === 'leaderboard') {
        const mode = url.searchParams.get('mode') || '';
        const kit = url.searchParams.get('kit') || '';
        const limit = url.searchParams.get('limit') || '10';
        const query = new URLSearchParams({ mode, kit, limit });
        await proxy(request, response, 'GET', `/leaderboard?${query}`);
        return;
      }
      sendJson(response, 400, { error: 'invalid_resource' });
      return;
    }
    if (request.method !== 'POST') {
      response.setHeader('Allow', 'GET, POST');
      sendJson(response, 405, { error: 'method_not_allowed' });
      return;
    }
    if (!isAllowedOrigin(request.headers.origin)) {
      sendJson(response, 403, { error: 'origin_not_allowed' });
      return;
    }
    const body = await readJson(request, 8192);
    const operation = mapOperation(body);
    await proxy(request, response, 'POST', operation.path, operation.body);
  } catch (error) {
    const invalidBody = error instanceof SyntaxError;
    sendJson(response, error.statusCode || (invalidBody ? 400 : 502), {
      error: error.message === 'request_too_large' ? 'request_too_large'
        : invalidBody ? 'invalid_json' : 'upstream_unavailable'
    });
  }
}

export function mapOperation(body) {
  if (body.operation === 'createTournament' && validText(body.name, 24) && validText(body.kit, 32)) {
    return { path: '/tournaments', body: { name: body.name, kit: body.kit } };
  }
  if (body.operation === 'tournament' && validText(body.name, 24)
      && ['start', 'resume', 'cancel'].includes(body.action)) {
    return {
      path: `/tournaments/${encodeURIComponent(body.name)}/${body.action}`,
      body: {}
    };
  }
  if (body.operation === 'arena' && validText(body.id, 32)
      && ['enable', 'disable', 'reset'].includes(body.action)) {
    return { path: `/arenas/${encodeURIComponent(body.id)}/${body.action}`, body: {} };
  }
  if (body.operation === 'arenaCompatibility' && validText(body.id, 32)
      && validStringList(body.modes, 32) && validStringList(body.kits, 32)) {
    return {
      path: `/arenas/${encodeURIComponent(body.id)}/compatibility`,
      body: { modes: body.modes, kits: body.kits }
    };
  }
  if (body.operation === 'configuration' && [
    'ffa.maximum-players',
    'duel.invitation-expiry-seconds',
    'friends.invitation-expiry-seconds'
  ].includes(body.key) && Number.isInteger(body.value)) {
    return { path: '/configuration', body: { key: body.key, value: body.value } };
  }
  const error = new Error('invalid_operation');
  error.statusCode = 400;
  throw error;
}

function validText(value, maximumLength) {
  return typeof value === 'string' && value.trim().length > 0 && value.length <= maximumLength;
}

function validStringList(value, maximumLength) {
  return Array.isArray(value) && value.length <= maximumLength
    && value.every((item) => typeof item === 'string' && item.length <= 32);
}

async function proxy(request, response, method, path, body) {
  const upstream = await fetch(paperApiUrl(path), {
    method,
    headers: {
      Authorization: `Bearer ${paperApiToken()}`,
      ...(body === undefined ? {} : { 'Content-Type': 'application/json' })
    },
    body: body === undefined ? undefined : JSON.stringify(body),
    signal: AbortSignal.timeout(method === 'POST' ? 35_000 : 10_000),
    cache: 'no-store'
  });
  const text = await upstream.text();
  response.statusCode = upstream.status;
  response.setHeader('Content-Type', upstream.headers.get('content-type') || 'application/json');
  response.setHeader('Cache-Control', 'no-store');
  response.setHeader('X-Content-Type-Options', 'nosniff');
  response.end(text);
}
