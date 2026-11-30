import {test} from 'node:test';
import assert from 'node:assert/strict';
import {DatabaseSync} from 'node:sqlite';
import {readFileSync} from 'node:fs';
import {createHash} from 'node:crypto';
import worker, {CallHub} from '../cloud-api/worker.js';
import {publicRoute} from '../cloud-gateway/public-router.js';
import {sharedApiPath} from '../lib/shared-api-paths.js';
import {decodeChatAttachment} from '../cloud-api/chat-attachments.js';
import pg from '../cloud-api/node_modules/pg/esm/index.mjs';

function createD1Mock(){
 const sql=new DatabaseSync(':memory:');
 sql.exec(readFileSync(new URL('../cloud-chat/migrations/0001_chat.sql',import.meta.url),'utf8'));
 sql.exec(readFileSync(new URL('../cloud-chat/migrations/0003_visibility.sql',import.meta.url),'utf8'));
 const db={
  prepare(query){
   return {
    bind(...args){
     return {
      async first(){const r=sql.prepare(query).get(...args);return r?{...r}:null;},
      async all(){return {results:sql.prepare(query).all(...args)};},
      async run(){return {meta:{changes:Number(sql.prepare(query).run(...args).changes)}};}
     };
    }
   };
  },
  async batch(statements){
   const out=[];
   for(const s of statements)out.push(await s.run());
   return out;
  }
 };
 return {sql,db};
}

function createR2Mock(){
 const store=new Map();
 return {
  store,
  async put(key,value,opts={}){
   const bytes=value instanceof Uint8Array?Buffer.from(value):Buffer.from(value);
   store.set(key,{bytes,size:bytes.byteLength,httpMetadata:opts.httpMetadata||{},customMetadata:opts.customMetadata||{}});
  },
  async head(key){
   const item=store.get(key);
   return item?{key,size:item.size,httpMetadata:item.httpMetadata}:null;
  },
  async get(key,opts={}){
   const item=store.get(key);
   if(!item)return null;
   let slice=item.bytes;
   if(opts.range){
    const start=opts.range.offset||0;
    const len=opts.range.length??(item.size-start);
    slice=item.bytes.subarray(start,start+len);
   }
   return {
    key,
    size:slice.byteLength,
    httpMetadata:item.httpMetadata,
    body:new ReadableStream({start(c){c.enqueue(slice);c.close();}})
   };
  },
  async delete(key){store.delete(key);}
 };
}

function setupPgMock({users,sessions,blocks=new Set(),friendships=new Set(),notifications=[],queries=[]}){
 const OrigClient=pg.Client;
 pg.Client=class MockPgClient{
  async connect(){}
  async end(){}
  async query(sqlText,params=[]){
   const s=sqlText.replace(/\s+/g,' ').trim();
   queries.push({s,params});
   if(s==='SELECT 1')return {rows:[{'?column?':1}]};
   if(s.includes('FROM kinnect_core.sessions s JOIN kinnect_core.users u')){
    const sess=sessions.get(params[0]);
    if(!sess||sess.expires<=params[1])return {rows:[]};
    const u=users.get(sess.userId);
    return u&&u.suspended===0?{rows:[u]}:{rows:[]};
   }
   if(s.startsWith('SELECT expires FROM kinnect_core.sessions WHERE token_hash=$1')){
    const sess=sessions.get(params[0]);
    return sess?{rows:[{expires:sess.expires}]}:{rows:[]};
   }
   if(s.startsWith('SELECT token_hash FROM kinnect_core.sessions WHERE user_id=$1')){
    const [userId,now]=params;
    const rows=[];
    for(const [tokenHash,sess] of sessions.entries()){
     if(sess.userId===userId&&sess.expires>now)rows.push({token_hash:tokenHash});
    }
    return {rows};
   }
   if(s.startsWith('SELECT id,name,username,profile FROM kinnect_core.users WHERE id=$1')){
    const u=users.get(params[0]);
    return u&&u.suspended===0?{rows:[u]}:{rows:[]};
   }
   if(s.startsWith('SELECT target AS id FROM kinnect_core.blocks')){
    const actor=params[0];
    const out=[];
    for(const b of blocks){
     const [a,t]=b.split(':');
     if(a===actor)out.push({id:t});
     else if(t===actor)out.push({id:a});
    }
    return {rows:out};
   }
   if(s.includes('FROM kinnect_core.blocks WHERE (actor=$1 AND target=ANY($2::text[]))')){
    const [actor,targets]=params;
    const hit=targets.some(t=>blocks.has(`${actor}:${t}`)||blocks.has(`${t}:${actor}`));
    return {rows:hit?[{1:1}]:[]};
   }
   if(s.includes('FROM kinnect_core.blocks WHERE (actor=$1 AND target=$2)')){
    const [a,b]=params;
    return {rows:(blocks.has(`${a}:${b}`)||blocks.has(`${b}:${a}`))?[{1:1}]:[]};
   }
   if(s.includes('FROM kinnect_core.blocks WHERE actor=ANY($1::text[])')){
    const ids=params[0]||[];
    const rows=[];
    for(const b of blocks){
     const [a,t]=b.split(':');
     if(ids.includes(a)&&ids.includes(t))rows.push({actor:a,target:t});
    }
    return {rows};
   }
   if(s.startsWith('SELECT id FROM kinnect_core.users WHERE id=ANY($1::text[]) AND suspended<>0')){
    return {rows:(params[0]||[]).filter(id=>users.get(id)?.suspended).map(id=>({id}))};
   }
   if(s.startsWith('SELECT id FROM kinnect_core.users WHERE id=ANY($1::text[]) AND suspended<>0 LIMIT 1')){
    const hit=(params[0]||[]).find(id=>users.get(id)?.suspended);
    return {rows:hit?[{id:hit}]:[]};
   }
   if(s.startsWith('SELECT * FROM kinnect_core.users WHERE id=ANY($1::text[]) AND suspended=0')){
    return {rows:(params[0]||[]).map(id=>users.get(id)).filter(u=>u&&u.suspended===0)};
   }
   if(s.startsWith('SELECT id,name,username,suspended,profile FROM kinnect_core.users WHERE id=ANY($1::text[])')){
    return {rows:(params[0]||[]).map(id=>users.get(id)).filter(Boolean)};
   }
   if(s.startsWith('SELECT id,suspended,profile FROM kinnect_core.users WHERE id=$1')){
    const u=users.get(params[0]);
    return {rows:u?[u]:[]};
   }
   if(s.includes('FROM kinnect_core.users u WHERE u.id=$2 AND u.suspended=0')){
    const [actor,sender]=params;
    const u=users.get(sender);
    const ok=u&&u.suspended===0&&!blocks.has(`${actor}:${sender}`)&&!blocks.has(`${sender}:${actor}`);
    return {rows:ok?[{1:1}]:[]};
   }
   if(s.includes('FROM kinnect_core.friendships')){
    const key=[params[0],params[1]].sort().join(':');
    return {rows:friendships.has(key)?[{1:1}]:[]};
   }
   if(s.startsWith('INSERT INTO kinnect_core.notifications')){
    notifications.push(params);
    return {rows:[]};
   }
   return {rows:[]};
  }
 };
 return ()=>{pg.Client=OrigClient;};
}

test('GET /api/call-config returns Google + Cloudflare STUN servers',async()=>{
 const token='a'.repeat(64);
 const tokenHash=createHash('sha256').update(token).digest('hex');
 const users=new Map([['u1',{id:'u1',username:'alice',name:'Alice',role:'user',suspended:0,created:1000,profile:{}}]]);
 const sessions=new Map([[tokenHash,{userId:'u1',expires:Date.now()+60000}]]);
 const restore=setupPgMock({users,sessions});
 try{
  const env={PREVIEW_KEY:'pk-test',HYPERDRIVE:{connectionString:'postgres://mock'}};
  const res=await worker.fetch(new Request('https://cloud.example/api/call-config',{headers:{'X-Kinnect-Preview':'pk-test',Cookie:`kinnect_session=${token}`}}),env);
  assert.equal(res.status,200);
  const data=await res.json();
  assert.ok(Array.isArray(data.iceServers));
  assert.ok(data.iceServers.some(s=>JSON.stringify(s.urls).includes('stun.l.google.com')));
  assert.ok(data.iceServers.some(s=>JSON.stringify(s.urls).includes('stun.cloudflare.com')));
 }finally{restore();}
});

test('R2 chat attachment upload, download, Range 206, and authorization guards',async()=>{
 const d1=createD1Mock();
 const r2=createR2Mock();
 const t1='1'.repeat(64),t2='2'.repeat(64),t3='3'.repeat(64);
 const h1=createHash('sha256').update(t1).digest('hex');
 const h2=createHash('sha256').update(t2).digest('hex');
 const h3=createHash('sha256').update(t3).digest('hex');
 const users=new Map([
  ['u1',{id:'u1',username:'u1',name:'User 1',role:'user',suspended:0,created:1000,profile:{}}],
  ['u2',{id:'u2',username:'u2',name:'User 2',role:'user',suspended:0,created:1000,profile:{}}],
  ['u3',{id:'u3',username:'u3',name:'Stranger',role:'user',suspended:0,created:1000,profile:{}}]
 ]);
 const sessions=new Map([
  [h1,{userId:'u1',expires:Date.now()+60000}],
  [h2,{userId:'u2',expires:Date.now()+60000}],
  [h3,{userId:'u3',expires:Date.now()+60000}]
 ]);
 const restore=setupPgMock({users,sessions});
 const pngBytes=Buffer.from([137,80,78,71,13,10,26,10,0,0,0,13,73,72,68,82]);
 const dataUrl='data:image/png;base64,'+pngBytes.toString('base64');
 try{
  const env={PREVIEW_KEY:'pk-test',HYPERDRIVE:{connectionString:'postgres://mock'},CHAT_DB:d1.db,MEDIA_BUCKET:r2};
  const sendRes=await worker.fetch(new Request('https://cloud.example/api/users/u2/messages',{
   method:'POST',
   headers:{'X-Kinnect-Preview':'pk-test','Content-Type':'application/json',Cookie:`kinnect_session=${t1}`},
   body:JSON.stringify({body:'Ảnh test',attachment:{name:'../pic.png',data:dataUrl},requestId:'nonce_r2_attachment_001'})
  }),env);
  assert.equal(sendRes.status,201);
  const sent=await sendRes.json();
  assert.equal(sent.message.attachment.type,'image/png');
  assert.equal(sent.message.attachment.kind,'image');
  assert.ok(sent.message.attachment.url.startsWith('/api/chat-attachments/'));
  assert.equal(r2.store.size,1);

  const attUrl='https://cloud.example'+sent.message.attachment.url;
  // Peer u2 can download + Range 206 + sandbox CSP
  const getRes=await worker.fetch(new Request(attUrl,{headers:{'X-Kinnect-Preview':'pk-test',Cookie:`kinnect_session=${t2}`}}),env);
  assert.equal(getRes.status,200);
  assert.equal(getRes.headers.get('Content-Security-Policy'),"default-src 'none'; sandbox");
  assert.equal(getRes.headers.get('Content-Type'),'image/png');
  const gotBytes=Buffer.from(await getRes.arrayBuffer());
  assert.deepEqual(gotBytes,pngBytes);

  const rangeRes=await worker.fetch(new Request(attUrl,{headers:{'X-Kinnect-Preview':'pk-test',Cookie:`kinnect_session=${t2}`,Range:'bytes=0-3'}}),env);
  assert.equal(rangeRes.status,206);
  assert.equal(rangeRes.headers.get('Content-Range'),`bytes 0-3/${pngBytes.length}`);
  assert.deepEqual(Buffer.from(await rangeRes.arrayBuffer()),pngBytes.subarray(0,4));

  // Stranger u3 gets 404
  const denyRes=await worker.fetch(new Request(attUrl,{headers:{'X-Kinnect-Preview':'pk-test',Cookie:`kinnect_session=${t3}`}}),env);
  assert.equal(denyRes.status,404);

  // Invalid magic / malformed base64 rejected
  assert.throws(()=>decodeChatAttachment({name:'bad.png',data:'not-a-data-url'}),{status:400});
 }finally{
  restore();
  d1.sql.close();
 }
});

test('CallHub DO handles 1-1 call signaling, group call, and typing without PC',async()=>{
 const d1=createD1Mock();
 d1.sql.exec("INSERT INTO chat_conversations VALUES('grp1','group',NULL,'Team','u1',1); INSERT INTO chat_members VALUES('grp1','u1','owner',1,NULL),('grp1','u2','member',1,NULL)");
 const users=new Map([
  ['u1',{id:'u1',username:'u1',name:'User 1',suspended:0,profile:{}}],
  ['u2',{id:'u2',username:'u2',name:'User 2',suspended:0,profile:{}}]
 ]);
 const sessions=new Map([
  ['h-u1',{userId:'u1',expires:Date.now()+60000}],
  ['h-u2',{userId:'u2',expires:Date.now()+60000}]
 ]);
 const restore=setupPgMock({users,sessions});
 try{
  const sockets=[];
  const fakeCtx={
   storage:{
    data:new Map(),
    async get(k){return this.data.get(k);},
    async put(obj){for(const [k,v]of Object.entries(obj))this.data.set(k,v);},
    async delete(keys){for(const k of keys)this.data.delete(k);},
    async setAlarm(){}
   },
   acceptWebSocket(ws){sockets.push(ws);},
   getWebSockets(){return sockets.filter(s=>!s.closed);}
  };
  const makeWs=(userId,peerId)=>{
   const sent=[];
   let attachment={peerId,userId,name:userId,username:userId,avatar:null,tokenHash:'h-'+userId,expires:Date.now()+60000,visible:false,groupCallId:null};
   return {
    sent,
    closed:false,
    send(raw){sent.push(JSON.parse(raw));},
    close(){this.closed=true;},
    serializeAttachment(a){attachment=a;},
    deserializeAttachment(){return attachment;}
   };
  };
  const hub=new CallHub(fakeCtx,{HYPERDRIVE:{connectionString:'postgres://mock'},CHAT_DB:d1.db});
  const ws1=makeWs('u1','p1');
  const ws2=makeWs('u2','p2');
  sockets.push(ws1,ws2);

  // Simulate 1-1 call: start -> incoming -> accept -> signal -> end
  await hub.webSocketMessage(ws1,ws1.deserializeAttachment(),undefined).catch(()=>{});
  await hub.handleCallMessage(ws1,ws1.deserializeAttachment(),{type:'call-start',to:'u2',mode:'video',requestId:'req-1'});
  const ringing=ws1.sent.find(m=>m.type==='call-ringing');
  const incoming=ws2.sent.find(m=>m.type==='call-incoming');
  assert.ok(ringing?.callId);
  assert.equal(incoming?.callId,ringing.callId);
  assert.equal(incoming?.mode,'video');

  await hub.handleCallMessage(ws2,ws2.deserializeAttachment(),{type:'call-accept',callId:ringing.callId});
  assert.ok(ws1.sent.some(m=>m.type==='call-accepted'&&m.callId===ringing.callId));
  assert.ok(ws2.sent.some(m=>m.type==='call-accepted'&&m.callId===ringing.callId));

  await hub.handleCallMessage(ws1,ws1.deserializeAttachment(),{type:'call-signal',callId:ringing.callId,description:{type:'offer',sdp:'v=0'}});
  assert.ok(ws2.sent.some(m=>m.type==='call-signal'&&m.description?.sdp==='v=0'));

  await hub.handleCallMessage(ws1,ws1.deserializeAttachment(),{type:'call-end',callId:ringing.callId});
  assert.ok(ws2.sent.some(m=>m.type==='call-ended'&&m.callId===ringing.callId));

  // Group call join -> signal -> leave
  await hub.handleGroupCallMessage(ws1,ws1.deserializeAttachment(),{type:'group-call-join',groupId:'grp1',mode:'video'});
  await hub.handleGroupCallMessage(ws2,ws2.deserializeAttachment(),{type:'group-call-join',groupId:'grp1',mode:'video'});
  const joined2=ws2.sent.find(m=>m.type==='group-call-joined');
  assert.equal(joined2.groupId,'grp1');
  assert.deepEqual(joined2.peers,['p1']);
  await hub.handleGroupCallMessage(ws2,ws2.deserializeAttachment(),{type:'group-call-signal',to:'p1',description:{type:'offer',sdp:'v=0-grp'}});
  assert.ok(ws1.sent.some(m=>m.type==='group-call-signal'&&m.from==='p2'&&m.description?.sdp==='v=0-grp'));
  await hub.handleGroupCallMessage(ws1,ws1.deserializeAttachment(),{type:'group-call-leave'});
  await hub.handleGroupCallMessage(ws2,ws2.deserializeAttachment(),{type:'group-call-leave'});

  // Typing
  await hub.handleTypingMessage(ws1,ws1.deserializeAttachment(),{type:'chat-typing',kind:'direct',targetId:'u2',typing:true});
  assert.ok(ws2.sent.some(m=>m.type==='chat-typing'&&m.userId==='u1'&&m.typing===true));

  // Live room: create -> join -> chat -> signal -> leave
  await hub.handleLiveMessage(ws1,ws1.deserializeAttachment(),{type:'create',title:'Live Test',liveMode:'chat'});
  const hostJoined=ws1.sent.find(m=>m.type==='joined'&&m.role==='host');
  assert.ok(hostJoined?.room?.id);
  await hub.handleLiveMessage(ws2,ws2.deserializeAttachment(),{type:'join',room:hostJoined.room.id});
  const viewerJoined=ws2.sent.find(m=>m.type==='joined'&&m.role==='viewer');
  assert.equal(viewerJoined.host,'p1');
  assert.ok(ws1.sent.some(m=>m.type==='peer'&&m.id==='p2'));
  await hub.handleLiveMessage(ws2,ws2.deserializeAttachment(),{type:'chat',text:'Hello live'});
  assert.ok(ws1.sent.some(m=>m.type==='chat'&&m.text==='Hello live'));
  await hub.handleLiveMessage(ws1,ws1.deserializeAttachment(),{type:'signal',to:'p2',description:{type:'offer',sdp:'v=0-live'}});
  assert.ok(ws2.sent.some(m=>m.type==='signal'&&m.from==='p1'&&m.description?.sdp==='v=0-live'));
  await hub.handleLiveMessage(ws1,ws1.deserializeAttachment(),{type:'leave'});
  assert.ok(ws2.sent.some(m=>m.type==='ended'&&m.room===hostJoined.room.id));
 }finally{
  restore();
  d1.sql.close();
 }
});

test('cloud-gateway sharedApiPath & WS fallback work with PC offline',async()=>{
 assert.equal(sharedApiPath('/api/call-config','GET'),true);
 assert.equal(sharedApiPath('/api/chat-attachments/att-1','GET'),true);
 assert.equal(sharedApiPath('/api/groups/grp-1/call','GET'),true);
 assert.equal(sharedApiPath('/api/friends','GET'),true);
 assert.equal(sharedApiPath('/api/wallet','GET'),true);
 assert.equal(sharedApiPath('/api/store','GET'),true);
 assert.equal(sharedApiPath('/api/economy','GET'),true);
 assert.equal(sharedApiPath('/api/live/rooms','GET'),true);
 assert.equal(sharedApiPath('/api/live/gifts','GET'),true);

 const originalFetch=globalThis.fetch;
 try{
  globalThis.fetch=async()=>{throw new Error('PC offline');};
  let cloudPath='';
  const env={
   PREVIEW_KEY:'pk-test',
   LEGACY_ORIGIN:'https://app.kinnect.io.vn',
   CLOUD_API:{
    async fetch(req){
     cloudPath=new URL(req.url).pathname;
     if(cloudPath==='/api/me')return Response.json({user:{id:'u1'}});
     return new Response(null,{status:200});
    }
   }
  };
  const cfgRes=await publicRoute(new Request('https://kinnect-allocation.vuanh97nd.workers.dev/api/call-config'),env);
  assert.equal(cfgRes.status,200);
  assert.equal(cfgRes.headers.get('X-Kinnect-Backend'),'cloud');
  assert.equal(cloudPath,'/api/call-config');

  // Same-origin custom domain loop prevention + WS routing to CLOUD_API
  const wsRes=await publicRoute(new Request('https://app.kinnect.io.vn/',{headers:{Upgrade:'websocket',Cookie:'kinnect_session=s1'}}),env);
  assert.equal(wsRes.status,200);
  assert.equal(cloudPath,'/');
 }finally{
  globalThis.fetch=originalFetch;
 }
});

test('scheduled cron pings Supabase Hyperdrive to prevent 7-day auto-pause',async()=>{
 const queries=[];
 const restore=setupPgMock({users:new Map(),sessions:new Map(),queries});
 try{
  const waits=[];
  await worker.scheduled({}, {HYPERDRIVE:{connectionString:'postgres://main'},CHAT_HYPERDRIVE:{connectionString:'postgres://chat'}}, {waitUntil:p=>waits.push(p)});
  await Promise.all(waits);
  assert.equal(queries.filter(q=>q.s==='SELECT 1').length,2);
 }finally{restore();}
});
