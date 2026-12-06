import http from 'node:http';
import { WebSocketServer, WebSocket } from 'ws';
import { isAllowedOrigin, isAuthenticated } from './lib/session.js';
import { paperApiToken, paperApiUrl } from './lib/paper.js';

const server = http.createServer((request, response) => {
  response.writeHead(404, { 'Cache-Control': 'no-store' });
  response.end();
});
const sockets = new Set();
const webSocketServer = new WebSocketServer({ noServer: true, maxPayload: 1024 });
let pollTimer;
let polling = false;

server.on('upgrade', (request, socket, head) => {
  if (new URL(request.url, 'https://dashboard.invalid').pathname !== '/api/live'
      || !isAllowedOrigin(request.headers.origin)
      || !isAuthenticated(request)
      || sockets.size >= 100) {
    socket.write('HTTP/1.1 401 Unauthorized\r\nConnection: close\r\n\r\n');
    socket.destroy();
    return;
  }
  webSocketServer.handleUpgrade(request, socket, head, (webSocket) => {
    webSocketServer.emit('connection', webSocket, request);
  });
});

webSocketServer.on('connection', (webSocket) => {
  sockets.add(webSocket);
  webSocket.on('close', () => {
    sockets.delete(webSocket);
    if (sockets.size === 0 && pollTimer) {
      clearInterval(pollTimer);
      pollTimer = undefined;
    }
  });
  webSocket.on('error', () => sockets.delete(webSocket));
  if (!pollTimer) {
    void publishSnapshot();
    pollTimer = setInterval(() => void publishSnapshot(), 5000);
  }
});

async function publishSnapshot() {
  if (polling || sockets.size === 0) return;
  polling = true;
  try {
    const response = await fetch(paperApiUrl('/snapshot'), {
      headers: { Authorization: `Bearer ${paperApiToken()}` },
      signal: AbortSignal.timeout(8000),
      cache: 'no-store'
    });
    if (!response.ok) throw new Error('Paper API rejected the live snapshot request');
    const payload = JSON.stringify({ type: 'snapshot', data: await response.json() });
    for (const client of sockets) {
      if (client.readyState === WebSocket.OPEN) client.send(payload);
    }
  } catch {
    const payload = JSON.stringify({ type: 'error', message: 'No se pudo actualizar el estado del servidor.' });
    for (const client of sockets) {
      if (client.readyState === WebSocket.OPEN) client.send(payload);
    }
  } finally {
    polling = false;
  }
}

export default server;
