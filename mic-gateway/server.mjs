import { createServer as httpsServer } from 'node:https';
import { createServer as httpServer } from 'node:http';
import { createHash } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { pathToFileURL } from 'node:url';

const load = path => readFileSync(new URL(path, import.meta.url), 'utf8');
const page = load('./phone_mic.html')
  .replace('<!-- hosted-pairing -->', () => '<script>' + load('./pairing.js') + '</script>');
const scripts = [...page.matchAll(/<script>([\s\S]*?)<\/script>/g)].map(
  m => "'sha256-" + createHash('sha256').update(m[1].replace(/\r\n?/g, '\n')).digest('base64') + "'");
if (scripts.length !== 2) throw new Error('Missing microphone scripts');
const packet = /^[0-9a-f]{32}\n[A-Za-z0-9_-]{38,24543}$/;
const credential = /^Bearer ([A-Za-z0-9_-]{43})$/;
const MAX_BYTES = 24576;

function finish(res, status, text = '') {
  if (res.destroyed || res.writableEnded) return;
  res.writeHead(status, {'Content-Type': text === page ? 'text/html; charset=utf-8' : 'text/plain; charset=utf-8'});
  res.end(text);
}

async function read(req) {
  const chunks = [];
  let size = 0;
  for await (const chunk of req) {
    size += chunk.length;
    if (size > MAX_BYTES) throw new Error('oversize');
    chunks.push(chunk);
  }
  return Buffer.concat(chunks).toString('utf8');
}

// Single process, memory only. Both the public page and signaling require TLS.
export function gateway(origin, { key, cert, behindProxy = false, pollMs = 18000, pairMs = 11000, ttlMs = 45000 } = {}) {
  if (!/^https:\/\/[a-z0-9.-]+(?::[0-9]+)?$/.test(origin) || new URL(origin).origin !== origin)
    throw new Error('MIC_ORIGIN must be the public HTTPS origin');
  if (!behindProxy && (!key || !cert)) throw new Error('Missing HTTPS key or certificate chain');
  if (behindProxy && (key || cert)) throw new Error('Choose one TLS termination mode');
  const rooms = new Map();
  let waiting = 0;

  function deliver(room) {
    if (!room.listener) return;
    for (const item of room.queue.values()) {
      if (item.sent) continue;
      item.sent = true;
      room.listener(item.data);
      break;
    }
  }

  function closeRoom(id, room) {
    rooms.delete(id);
    room.listener?.('');
    for (const item of room.queue.values()) item.done(410);
  }

  function expire() {
    for (const [id, room] of rooms) {
      if (room.until > Date.now()) continue;
      closeRoom(id,room);
    }
  }

  async function route(req, res) {
    const path = req.url;
    if (behindProxy && (req.socket.remoteAddress !== '127.0.0.1' || req.headers['x-forwarded-proto'] !== 'https'
        || req.headers.host !== new URL(origin).host)) return finish(res,403);
    res.setHeader('Cache-Control', 'no-store');
    res.setHeader('Referrer-Policy', 'no-referrer');
    res.setHeader('X-Content-Type-Options', 'nosniff');
    res.setHeader('Permissions-Policy', 'microphone=(self), camera=(), geolocation=()');
    res.setHeader('Content-Security-Policy', "default-src 'none'; connect-src 'self'; script-src " +
      scripts.join(' ') + "; style-src 'unsafe-inline'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'");
    if (req.method === 'GET' && path === '/healthz') return finish(res,200,'ok');
    if (req.method === 'GET' && path === '/') return finish(res, 200, page);
    if (req.method !== 'POST' || !['/v1/pair','/v1/open','/v1/listen','/v1/answer','/v1/close'].includes(path))
      return finish(res, 404);
    if (Number(req.headers['content-length']) > MAX_BYTES) return finish(res, 413);
    const mobile = path === '/v1/pair';
    const bearer = credential.exec(req.headers.authorization || '');
    if (mobile ? req.headers.origin !== origin || !!req.headers.authorization : (!bearer || req.headers.origin))
      return finish(res, 403);
    const id = mobile ? req.headers['x-mic-room'] :
      createHash('sha256').update(bearer[1]).digest('base64url');
    if (typeof id !== 'string' || !/^[A-Za-z0-9_-]{43}$/.test(id)) return finish(res, 400);
    const data = await read(req);
    if (res.destroyed) return;
    let room = rooms.get(id);
    if (room && room.until <= Date.now()) {
      closeRoom(id, room);
      room = undefined;
    }
    if (path === '/v1/close') {
      if (data) return finish(res,400);
      if (room) closeRoom(id,room);
      return finish(res,200,'ok');
    }
    if (path === '/v1/open') {
      if (data) return finish(res, 400);
      if (!room) {
        if (rooms.size >= 1024) return finish(res, 503);
        room = {queue:new Map()};
        rooms.set(id, room);
      }
      room.until = Date.now() + ttlMs;
      return finish(res, 200, 'ok');
    }
    if (!room) return finish(res, 410);
    if (!mobile) room.until = Date.now() + ttlMs;
    if (path === '/v1/listen') {
      if (data) return finish(res, 400);
      room.listener?.('');
      function release(text) {
        if (room.listener !== release) return;
        clearTimeout(timer);
        room.listener = null;
        finish(res, 200, text);
      }
      const timer = setTimeout(release, pollMs, '');
      res.once('close', () => release(''));
      room.listener = release;
      deliver(room);
      return;
    }
    if (!packet.test(data)) return finish(res, 400);
    const request = data.slice(0,32);
    if (path === '/v1/answer') {
      const item = room.queue.get(request);
      if (!item?.sent) return finish(res, 410);
      item.done(200, data.slice(33));
      return finish(res, 200);
    }
    if (room.queue.has(request) || room.queue.size >= 8 || waiting >= 512) return finish(res, 429);
    function done(status, body) {
      if (room.queue.get(request)?.done !== done) return;
      room.queue.delete(request);
      waiting--;
      clearTimeout(timer);
      finish(res, status, body);
    }
    const timer = setTimeout(done, pairMs, 504);
    res.once('close', () => done(499));
    waiting++;
    room.queue.set(request, {data,done});
    deliver(room);
  }

  const handler = (req,res) => { route(req,res).catch(() => finish(res,400)); };
  const limits = {requestTimeout:10000,headersTimeout:8000,maxHeaderSize:4096};
  const server = behindProxy ? httpServer(limits,handler) :
    httpsServer({...limits,key,cert,minVersion:'TLSv1.2',handshakeTimeout:6000},handler);
  server.maxConnections = 2048;
  const clock = setInterval(expire, 5000).unref();
  server.on('close', () => clearInterval(clock));
  return server;
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  const {MIC_ORIGIN, MIC_TLS_KEY, MIC_TLS_CERT, MIC_BIND='127.0.0.1', PORT='8734', MIC_PROXY='0'} = process.env;
  const behindProxy = MIC_PROXY === '1';
  if (!['0','1'].includes(MIC_PROXY) || (behindProxy && (MIC_BIND !== '127.0.0.1' || MIC_TLS_KEY || MIC_TLS_CERT)))
    throw new Error('Proxy mode requires loopback only and no Node TLS credentials');
  if (!behindProxy && (!MIC_TLS_KEY || !MIC_TLS_CERT)) throw new Error('Set MIC_TLS_KEY and MIC_TLS_CERT to PEM file paths');
  if (!/^[0-9]+$/.test(PORT) || +PORT < 1 || +PORT > 65535) throw new Error('Invalid port');
  const identity = () => ({key:readFileSync(MIC_TLS_KEY),cert:readFileSync(MIC_TLS_CERT)});
  const server = gateway(MIC_ORIGIN,behindProxy ? {behindProxy} : identity());
  if (!behindProxy) process.on('SIGHUP',()=>{
    try { server.setSecureContext({...identity(),minVersion:'TLSv1.2'}); }
    catch { console.error('Could not reload HTTPS certificate'); }
  });
  server.listen(Number(PORT), MIC_BIND, () => console.log('Pairing service ready on port',PORT));
}
