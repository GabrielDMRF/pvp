import assert from 'node:assert/strict';
import test from 'node:test';
import {
  createSession,
  isAllowedOrigin,
  isAuthenticated,
  sessionCookie
} from '../api/lib/session.js';
import { mapOperation } from '../api/panel.js';
import { paperApiUrl } from '../api/lib/paper.js';

test('signed HttpOnly session cookie authenticates and rejects tampering', () => {
  const previous = {
    password: process.env.PANEL_PASSWORD,
    secret: process.env.PANEL_SESSION_SECRET,
    origin: process.env.PANEL_ORIGIN,
    nodeEnv: process.env.NODE_ENV
  };
  process.env.PANEL_PASSWORD = 'a-long-dashboard-password';
  process.env.PANEL_SESSION_SECRET = 'test-session-secret-with-at-least-32-characters';
  process.env.PANEL_ORIGIN = 'https://panel.example.test';
  process.env.NODE_ENV = 'production';

  try {
    const cookie = sessionCookie(createSession(process.env.PANEL_SESSION_SECRET));
    const signedValue = cookie.split(';', 1)[0];
    const [cookieName, value] = signedValue.split('=');
    const [payload, signature] = value.split('.');
    const replacement = signature.endsWith('A') ? 'B' : 'A';
    const tampered = `${cookieName}=${payload}.${signature.slice(0, -1)}${replacement}`;
    assert.match(cookie, /HttpOnly/);
    assert.match(cookie, /SameSite=Strict/);
    assert.match(cookie, /Secure/);
    assert.equal(isAuthenticated({ headers: { cookie: signedValue } }), true);
    assert.equal(isAuthenticated({ headers: { cookie: tampered } }), false);
    assert.equal(isAllowedOrigin('https://panel.example.test'), true);
    assert.equal(isAllowedOrigin('https://attacker.example.test'), false);
  } finally {
    restore('PANEL_PASSWORD', previous.password);
    restore('PANEL_SESSION_SECRET', previous.secret);
    restore('PANEL_ORIGIN', previous.origin);
    restore('NODE_ENV', previous.nodeEnv);
  }
});

test('dashboard proxy only maps explicit admin operations', () => {
  assert.deepEqual(mapOperation({
    operation: 'tournament',
    name: 'saturday-cup',
    action: 'start'
  }), {
    path: '/tournaments/saturday-cup/start',
    body: {}
  });
  assert.throws(() => mapOperation({
    operation: 'console',
    command: 'op attacker'
  }), (error) => error.statusCode === 400);
});

test('production Paper API URL must use HTTPS and cannot embed credentials', () => {
  const previous = {
    url: process.env.PAPER_API_URL,
    token: process.env.PAPER_API_TOKEN,
    nodeEnv: process.env.NODE_ENV
  };
  process.env.PAPER_API_TOKEN = 'paper-api-test-token-with-at-least-32-characters';
  process.env.NODE_ENV = 'production';
  try {
    process.env.PAPER_API_URL = 'https://api.example.test';
    assert.equal(paperApiUrl('/snapshot').pathname, '/api/v1/snapshot');
    process.env.PAPER_API_URL = 'http://api.example.test';
    assert.throws(() => paperApiUrl('/snapshot'));
    process.env.PAPER_API_URL = 'https://user:password@api.example.test';
    assert.throws(() => paperApiUrl('/snapshot'));
  } finally {
    restore('PAPER_API_URL', previous.url);
    restore('PAPER_API_TOKEN', previous.token);
    restore('NODE_ENV', previous.nodeEnv);
  }
});

function restore(name, value) {
  if (value === undefined) delete process.env[name];
  else process.env[name] = value;
}
