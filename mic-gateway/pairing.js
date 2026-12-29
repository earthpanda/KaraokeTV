'use strict';
window.hostedMic=(()=>{
  const pairing=/^#v1\.([A-Za-z0-9_-]{43})\.([A-Za-z0-9_-]{43})$/.exec(location.hash);
  function base64url(bytes){
    return btoa(String.fromCharCode(...bytes)).replace(/\+/g,'-').replace(/\//g,'_').replace(/=+$/,'');
  }
  function decodeUrl(text){
    return Uint8Array.from(atob(text.replace(/-/g,'+').replace(/_/g,'/')),c=>c.charCodeAt(0));
  }
  async function signal(client,path,body){
    const [,room,secret]=pairing;
    const id=Array.from(crypto.getRandomValues(new Uint8Array(16)),v=>v.toString(16).padStart(2,'0')).join('');
    const encoder=new TextEncoder();
    const aes=await crypto.subtle.importKey('raw',decodeUrl(secret),'AES-GCM',false,['encrypt','decrypt']);
    const params=(iv,direction)=>({name:'AES-GCM',iv,additionalData:encoder.encode('v1.'+room+'.'+id+'.'+direction)});
    const nonce=crypto.getRandomValues(new Uint8Array(12));
    const request=encoder.encode([path,client,body].join('\n'));
    const encrypted=await crypto.subtle.encrypt(params(nonce,'request'),aes,request);
    const controller=new AbortController();
    const timeout=setTimeout(()=>controller.abort(),path==='ready'?7500:12500);
    try{
      const res=await fetch('/v1/pair',{method:'POST',redirect:'error',credentials:'omit',
        headers:{'X-Mic-Room':room},signal:controller.signal,
        body:id+'\n'+base64url([...nonce,...new Uint8Array(encrypted)])});
      if(res.status===410)throw Object.assign(new Error('expired'),{status:403});
      if(!res.ok)throw new Error('offline');
      const text=await res.text();
      if(text.length>24576)throw new Error('invalid response');
      const data=decodeUrl(text);
      const bytes=await crypto.subtle.decrypt(params(data.slice(0,12),'response'),aes,data.slice(12));
      const reply=new TextDecoder().decode(bytes);
      if(!reply.startsWith('200\n'))throw Object.assign(new Error(reply.slice(4)),{status:Number(reply.slice(0,3))});
      return reply.slice(4);
    }finally{clearTimeout(timeout);}
  }

  // Stream 0 is negotiated on both ends before the first offer. No signaling
  // requests for volume, identity, mute, heartbeats or disconnect.
  function controls(pc,disconnected,kind="mix"){
    const channel=pc.createDataChannel(kind,{negotiated:true,id:0});
    const pending=new Map();
    let sequence=0;
    channel.onmessage=event=>{
      const split=event.data.indexOf('\n');
      const done=pending.get(event.data.slice(0,split));
      if(done)done(event.data.slice(split+1));
    };
    channel.onclose=()=>{
      for(const finish of pending.values())finish(null);
      disconnected();
    };
    channel.request=(path,body)=>new Promise((resolve,reject)=>{
      if(channel.readyState!=='open')return reject(new Error('channel closed'));
      const id=String(++sequence);
      channel.send([id,path,body].join('\n'));
      if(path==='leave')return resolve('ok');
      const timer=setTimeout(()=>finish(null),kind==="songs" && (path==="list" || path==="local") ? 21000 : kind==="songs" ? 4200 : 2600);
      function finish(value){
        clearTimeout(timer);
        pending.delete(id);
        if(value===null)reject(new Error('no reply'));else resolve(value);
      }
      pending.set(id,finish);
    });
    return channel;
  }

  function checkLocalAnswer(answer){
    const candidates=answer.split(/\r?\n/).filter(line=>line.startsWith('a=candidate:'));
    if(!candidates.length)throw new Error('no LAN address');
    for(const candidate of candidates){
      const f=candidate.split(/ +/),ip=f[4].split('.').map(Number);
      if(f[2].toLowerCase()!=='udp'||f[6]!=='typ'||f[7]!=='host'||
        ip.length!==4 || ip.join('.')!==f[4] || ip.some(n=>!Number.isInteger(n)||n<0||n>255) ||
        !(ip[0]===10 || (ip[0]===192&&ip[1]===168) || (ip[0]===172&&ip[1]>=16&&ip[1]<=31)))
        throw new Error('invalid LAN address');
    }
  }
  return {valid:!!pairing,signal,controls,checkLocalAnswer};
})();
