export function paperApiUrl(path) {
  const configured = process.env.PAPER_API_URL;
  const token = process.env.PAPER_API_TOKEN;
  if (!configured || !token || token.length < 32) {
    throw new Error('Paper API environment is incomplete');
  }
  const base = new URL(configured);
  if (base.username || base.password
      || (process.env.NODE_ENV === 'production' && base.protocol !== 'https:')) {
    throw new Error('Paper API URL must use HTTPS and must not contain credentials');
  }
  const apiRoot = `${base.toString().replace(/\/+$/, '')}/api/v1/`;
  return new URL(path.replace(/^\//, ''), apiRoot);
}

export function paperApiToken() {
  const token = process.env.PAPER_API_TOKEN;
  if (!token || token.length < 32) throw new Error('Paper API token is not configured securely');
  return token;
}
