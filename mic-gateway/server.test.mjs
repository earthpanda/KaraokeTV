import { test, after } from 'node:test';
import { execFileSync } from 'node:child_process';
import { request } from 'node:https';
import { connect } from 'node:net';
import { mkdtempSync, readFileSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import assert from 'node:assert/strict';
import { createHash, randomBytes } from 'node:crypto';
import { once } from 'node:events';
import { gateway } from './server.mjs';

const origin = 'https://mic.example.org';
const dir = mkdtempSync(join(tmpdir(),'mic-tls-'));
after(()=>rmSync(dir,{recursive:true,force:true}));
const privateKey=join(dir,'test.key');
const cert=execFileSync('openssl',['req','-x509','-newkey','ec','-pkeyopt','ec_paramgen_curve:prime256v1',
  '-nodes','-days','1','-keyout',privateKey,'-subj','/CN=localhost','-addext','subjectAltName=IP:127.0.0.1']);
const key=readFileSync(privateKey);
const payload = () => randomBytes(16).toString('hex') + '\n' + randomBytes(64).toString('base64url');
function identity() {
  const token = randomBytes(32).toString('base64url');
  const room = createHash('sha256').update(token).digest('base64url');
  return {tv:{Authorization:'Bearer '+token}, phone:{Origin:origin,'X-Mic-Room':room}};
}

async function start(t, options) {
  const server = gateway(origin, { key, cert, ...options });
  server.listen(0,'127.0.0.1');
  await once(server,'listening');
  t.after(() => {server.close(); server.closeAllConnections();});
  const port = server.address().port;
  const send = (action,headers,body='')=>new Promise((resolve,reject)=>{
    const req=request({hostname:'127.0.0.1',port,ca:cert,agent:false,headers,
      method:action?'POST':'GET',path:action?'/v1/'+action:'/'},res=>{
      let content='';
      res.setEncoding('utf8');
      res.on('data',chunk=>content+=chunk);
      res.on('end',()=>resolve({status:res.statusCode,headers:new Headers(res.headers),text:()=>content}));
      res.on('error',reject);
    });
    req.on('error',reject);
    req.end(body);
  });
  send.port=port;
  return send;
}

test('no cleartext page or redirect on the TLS listener',async t=>{
  const send=await start(t);
  const socket=connect(send.port,'127.0.0.1');
  const chunks=[];
  socket.on('data',d=>chunks.push(d));
  socket.on('error',e=>{assert.equal(e.code,'ECONNRESET');});
  socket.write('GET / HTTP/1.1\r\nHost: localhost\r\n\r\n');
  await new Promise(r=>socket.once('close',r));
  assert.doesNotMatch(Buffer.concat(chunks).toString(),/HTTP\/|<html|location:/i);
  assert.equal((await send()).status,200);
});

test('one self-contained microphone page with matching CSP on both mobile platforms', async t=>{
  const send = await start(t);
  const res = await send();
  const html = await res.text();
  assert.match(html,/开启麦克风/);
  assert.match(html,/window\.hostedMic=/);
  assert.match(res.headers.get('permissions-policy'),/microphone=\(self\)/);
  assert.equal(res.headers.get('cache-control'),'no-store');
  for (const m of html.matchAll(/<script>([\s\S]*?)<\/script>/g)) {
    const digest = createHash('sha256').update(m[1].replace(/\r\n?/g,'\n')).digest('base64');
    assert.ok(res.headers.get('content-security-policy').includes(digest));
  }
  assert.equal((await send('mix')).status,404);
});

test('four independent requests can be answered out of order, only by the paired receiver', async t=>{
  const send = await start(t,{pollMs:800,pairMs:2500});
  const a = identity(), b = identity();
  for (const device of [a,b]) assert.equal(await (await send('open',device.tv)).text(),'ok');
  const packets = Array.from({length:4},payload);
  const phones = packets.map(packet=>send('pair',a.phone,packet));
  const got = [];
  for (let i=0;i<4;i++) got.push(await (await send('listen',a.tv)).text());
  assert.deepEqual(new Set(got),new Set(packets));
  assert.equal((await send('answer',b.tv,got[0])).status,410);
  assert.equal((await send('pair',a.phone,got[0])).status,429);
  for (const packet of got.reverse()) assert.equal((await send('answer',a.tv,packet)).status,200);
  for (const [i,phone] of phones.entries()) assert.equal(await (await phone).text(),packets[i].slice(33));
  assert.equal((await send('answer',a.tv,got[0])).status,410);
});

test('reject wrong origin, expired rooms, invalid credentials, invalid and oversized envelopes', async t=>{
  const send = await start(t,{pollMs:35,pairMs:70,ttlMs:500});
  const a = identity();
  assert.equal((await send('pair',a.phone,payload())).status,410);
  assert.equal((await send('open',a.phone)).status,403);
  assert.equal((await send('open',a.tv)).status,200);
  assert.equal((await send('pair',{...a.phone,Origin:'https://other.example.org'},payload())).status,403);
  assert.equal((await send('pair',a.phone,'raw')).status,400);
  assert.equal((await send('pair',a.phone,'x'.repeat(24577))).status,413);
  assert.equal(await (await send('listen',a.tv)).text(),'');
  assert.equal((await send('pair',a.phone,payload())).status,504);
  await new Promise(r=>setTimeout(r,510));
  assert.equal((await send('pair',a.phone,payload())).status,410);
});

test('the phone origin must use HTTPS, without credentials or a path', ()=>{
  for (const url of [undefined,'http://localhost:8734','http://mic.example.org','https://user@mic.example.org','https://mic.example.org/path'])
    assert.throws(()=>gateway(url,{key,cert}),/MIC_ORIGIN/);
  assert.throws(()=>gateway(origin),/Missing HTTPS/);
});

test('explicit TV shutdown expires the QR and releases both waiting sides', async t=>{
  const send=await start(t);
  const a=identity();
  await send('open',a.tv);
  const pending=send('pair',a.phone,payload());
  assert.ok((await send('listen',a.tv)).text());
  const next=send('listen',a.tv);
  assert.equal((await send('close',a.tv)).status,200);
  assert.equal((await pending).status,410);
  const listener=await next;
  assert.ok(listener.status===410 || (listener.status===200 && !listener.text()));
  assert.equal((await send('pair',a.phone,payload())).status,410);
});

test('proxy mode is opt-in and requires the configured host and HTTPS forwarding', async t=>{
  const server=gateway(origin,{behindProxy:true});
  server.listen(0,'127.0.0.1');
  await once(server,'listening');
  t.after(()=>{server.close();server.closeAllConnections();});
  const {request:plain}=await import('node:http');
  const query=headers=>new Promise((resolve,reject)=>{
    const req=plain({host:'127.0.0.1',port:server.address().port,path:'/healthz',headers},res=>{
      res.resume();
      resolve(res.statusCode);
    });
    req.on('error',reject);req.end();
  });
  assert.equal(await query({Host:'mic.example.org'}),403);
  assert.equal(await query({Host:'wrong.invalid','X-Forwarded-Proto':'https'}),403);
  assert.equal(await query({Host:'mic.example.org','X-Forwarded-Proto':'https'}),200);
});
