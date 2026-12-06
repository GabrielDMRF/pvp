export function sendJson(response, status, value) {
  response.statusCode = status;
  response.setHeader('Content-Type', 'application/json; charset=utf-8');
  response.setHeader('Cache-Control', 'no-store');
  response.setHeader('X-Content-Type-Options', 'nosniff');
  response.end(JSON.stringify(value));
}

export async function readJson(request, maximumBytes = 8192) {
  if (request.body && typeof request.body === 'object') {
    const serialized = JSON.stringify(request.body);
    if (Buffer.byteLength(serialized, 'utf8') > maximumBytes) {
      throw new Error('request_too_large');
    }
    return request.body;
  }
  let size = 0;
  const chunks = [];
  for await (const chunk of request) {
    size += chunk.length;
    if (size > maximumBytes) throw new Error('request_too_large');
    chunks.push(chunk);
  }
  if (size === 0) return {};
  const value = JSON.parse(Buffer.concat(chunks).toString('utf8'));
  if (!value || Array.isArray(value) || typeof value !== 'object') {
    throw new Error('invalid_json');
  }
  return value;
}
