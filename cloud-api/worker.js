import pg from 'pg';
import {createPostgresIdentity} from '../lib/postgres-identity.js';
import {gardenApiPath} from '../lib/shared-api-paths.js';
import {postgresGardenTransaction} from '../lib/games/gardens/postgres.js';
import {gardensRoute} from './gardens-routes.js';
import {createPostgresWallet} from '../lib/postgres-wallet.js';
import {DEFAULT_ECONOMY} from '../lib/economy.js';
import {cloudChatRoute} from './chat-routes.js';
import {createHash,randomUUID,timingSafeEqual} from 'node:crypto';
import {backendRpc} from './backend-rpc.js';
import {register} from './registration.js';
import {profile} from './profile.js';
import {commerceRoute} from './commerce-routes.js';
import {nativeChatRoute} from './native-chat.js';
import {notificationRoute} from './notification-routes.js';
import {createPostgresChatAdapter} from '../lib/postgres-chat-adapter.js';
import {basicDirectory} from './basic-directory.js';
import {basicFeed,basicVideos,syncFeed} from './basic-feed.js';
import {createCallConfig} from '../lib/call-config.js';
import {serveChatAttachment} from './chat-attachments.js';
import {CallHub,revokeCallHubSession} from './call-hub.js';
import {oauthRoute} from './oauth-routes.js';
import {hasUser2fa,verifyUser2fa} from './two-factor-cloud.js';
import {isFcmConfigured,isValidAppleToken,isValidFcmToken,registerPushDevice,unregisterPushDevice} from './firebase-push.js';
export {AuthLimits} from './auth-limits.js';
export {UserEvents} from './realtime.js';
export {CallHub};
const json=(value,status=200,headers={})=>Response.json(value,{status,headers:{'Cache-Control':'no-store',...headers}});
const encoder=new TextEncoder();
const safeEqual=(a,b)=>{
 if(typeof a!=='string'||typeof b!=='string')return false;
 const ba=encoder.encode(a),bb=encoder.encode(b);
 return ba.length>0&&ba.length===bb.length&&timingSafeEqual(ba,bb);
};
const cookie=req=>(req.headers.get('Cookie')||'').split(';').map(x=>x.trim()).find(x=>x.startsWith('kinnect_session='))?.slice(16)||'';
export default {async fetch(request,env,ctx){
 const path=new URL(request.url).pathname;
 if(path==='/health')return json({ok:true,service:'kinnect-cloud-api',preview:true,productionRouting:false,fcmConfigured:isFcmConfigured(env)});
 // Isolated integration environment until full route parity and data reconciliation.
 if(!env.PREVIEW_KEY||!safeEqual(request.headers.get('X-Kinnect-Preview')||'',env.PREVIEW_KEY))return json({error:'Not found'},404);
 if(path==='/internal/d1-query')return backendRpc(request,env);
 if(path==='/internal/auth-limit'){
  if(request.method!=='POST')return json({error:'Method not allowed'},405);
  const raw=await request.text();if(raw.length>256)return json({error:'Too large'},413);
  let body;try{body=JSON.parse(raw);}catch{return json({error:'Invalid JSON'},400);}
  if(!/^[a-f0-9]{64}$/.test(body?.key||''))return json({error:'Invalid key'},400);
  return env.AUTH_LIMITS.get(env.AUTH_LIMITS.idFromName(body.key)).fetch('https://limits/check');
 }
 if(path==='/internal/events'){
  if(request.method!=='POST')return json({error:'Method not allowed'},405);
  const raw=await request.text();if(raw.length>2048)return json({error:'Too large'},413);
  let body;try{body=JSON.parse(raw);}catch{return json({error:'Invalid JSON'},400);}
  if(!/^[A-Za-z0-9_-]{1,100}$/.test(body.userId||'')||!['notify','revoke'].includes(body.action)||body.action==='revoke'&&!/^[a-f0-9]{64}$/.test(body.tokenHash||''))return json({error:'Invalid event'},400);
  try {
    return await env.USER_EVENTS.get(env.USER_EVENTS.idFromName(body.userId)).fetch('https://events/'+body.action,{method:'POST',body:JSON.stringify({tokenHash:body.tokenHash})});
  } catch {
    return json({ok: true});
  }
 }
 const isGarden=gardenApiPath(path);
 if(!isGarden&&!['/','/api/cloud/ws','/api/register','/api/login','/api/me','/api/me/location','/api/me/avatar','/api/me/cover','/api/wallet','/api/logout','/api/cloud/events','/api/call-config','/api/economy','/api/live','/api/live/rooms','/api/live/gifts','/api/conversations','/api/notifications','/api/friends','/api/friend-requests','/api/friend-suggestions','/api/discover','/api/blocks','/api/bookmarks','/api/posts','/api/shorts','/api/devices/push','/api/push/decline','/api/reports','/internal/feed-sync'].includes(path)&&!path.startsWith('/api/oauth/')&&!/^\/api\/users\/[^/]+(?:\/(block|avatar|cover|stats|followers|following|follow|friend-request|friend-request\/respond|friendship))?$/.test(path)&&!path.startsWith('/api/cloud/conversations/')&&!path.startsWith('/api/store')&&!path.startsWith('/api/groups')&&!/^\/api\/users\/[^/]+\/messages$/.test(path)&&!/^\/api\/chat-messages\//.test(path)&&!/^\/api\/chat-preferences\//.test(path)&&!/^\/api\/(?:posts|shorts)\/[^/]+$/.test(path)&&!/^\/api\/posts\/[^/]+\/(?:like|reactions|comments(?:\/[^/]+(?:\/reaction)?)?|bookmark|share)$/.test(path)&&!/^\/api\/shorts\/[^/]+\/(?:like|comments(?:\/[^/]+(?:\/reaction)?)?)$/.test(path)&&!/^\/api\/chat-attachments\/[^/]+$/.test(path)&&!/^\/api\/posts\/[^/]+\/media$/.test(path)&&!/^\/api\/shorts\/[^/]+\/video$/.test(path))return json({error:'Cloud route not ready'},503);
 // Hyperdrive owns the private connection and verifies origin TLS against provider CA.
 // No database response caching: session revocations / wallet reads must be fresh.
 const token=cookie(request);
 if(isGarden&&!token)return json({code:'GARDEN_AUTH_REQUIRED',error:'Vui lòng đăng nhập.'},401);
 const hyperdrive=isGarden?(env.GARDENS_HYPERDRIVE||env.HYPERDRIVE):env.HYPERDRIVE;
 if(!hyperdrive&&!env.PC_POSTGRES_OPTIONS)return json({error:'Database binding not ready'},503);
 const client=new pg.Client(env.PC_POSTGRES_OPTIONS||{connectionString:hyperdrive.connectionString,connectionTimeoutMillis:10000,query_timeout:10000});
 const bgTasks=[];
 const runBackground=promise=>{
  const safe=Promise.resolve(promise).catch(()=>{});
  if(typeof ctx?.waitUntil==='function'){bgTasks.push(safe);return Promise.resolve();}
  return safe;
 };
 let chatClient;
 const chatEnvironment=async()=>{
  if(!env.CHAT_POSTGRES_OPTIONS&&!env.CHAT_HYPERDRIVE)return env;
  chatClient=new pg.Client(env.CHAT_POSTGRES_OPTIONS||{connectionString:env.CHAT_HYPERDRIVE.connectionString,connectionTimeoutMillis:10000,query_timeout:10000});
  await chatClient.connect();
  return {...env,CHAT_DB:createPostgresChatAdapter(chatClient)};
 };
 let stage='request';try{
  if(isGarden){
   stage='gardens-connect';await client.connect();
   const identity=createPostgresIdentity({client});
   // Keep session and gameplay reads in transactions for Hyperdrive freshness.
   const authenticate=()=>postgresGardenTransaction(client,()=>identity.authenticate(token));
   stage='gardens';return await gardensRoute({request,env,client,authenticate,chatEnvironment,json,runBackground});
  }
  if(!['GET','HEAD','POST','PATCH','DELETE'].includes(request.method))return json({error:'Method not allowed'},405);
  if(!['GET','HEAD'].includes(request.method)){
   const hasBody=Number(request.headers.get('Content-Length')||0)>0;
   if((request.method!=='DELETE'||hasBody)&&!request.headers.get('Content-Type')?.startsWith('application/json'))return json({error:'JSON required'},415);
   const origin=request.headers.get('Origin');
   if(origin){let parsed;try{parsed=new URL(origin);}catch{return json({error:'Origin rejected'},403);}if(parsed.origin!==new URL(request.url).origin)return json({error:'Origin rejected'},403);}
  }
  stage='postgres-connect';await client.connect();stage='identity';const identity=createPostgresIdentity({client});
  if(path==='/internal/feed-sync')return syncFeed(request,client,json);
  const oauth=await oauthRoute({request,env,client,identity,json});if(oauth)return oauth;
  if(path==='/api/login'||path==='/api/register'){
   if(request.method!=='POST')return json({error:'Method not allowed'},405);
   const address=request.headers.get('X-Kinnect-Client-IP')||request.headers.get('CF-Connecting-IP')||'unknown';
   let allowed = true;
   try {
     if (env.AUTH_LIMITS) {
       const bucket = env.AUTH_LIMITS.get(env.AUTH_LIMITS.idFromName(createHash('sha256').update(address).digest('hex')));
       const res = await bucket.fetch('https://limits/check');
       if (res.ok) {
         const body = await res.json();
         allowed = body.allowed !== false;
       }
     }
   } catch {
     allowed = true;
   }
   if (!allowed) return json({error:'Thử lại sau một phút.'},429);
   const raw=await request.text();if(raw.length>4096)return json({error:'Too large'},413);
   let input;try{input=JSON.parse(raw);}catch{return json({error:'Invalid JSON'},400);}
   if(!input||typeof input!=='object'||Array.isArray(input))return json({error:'Invalid JSON'},400);
   if(path==='/api/register'){
    if(env.KINNECT_INTERNAL_TESTING==='1'){
     const expected=typeof env.KINNECT_INVITE_CODE==='string'?env.KINNECT_INVITE_CODE.trim():'';
     const provided=typeof input.inviteCode==='string'?input.inviteCode.trim():'';
     if(expected.length<8||!safeEqual(provided,expected))return json({error:'Kinnect đang trong giai đoạn thử nghiệm nội bộ, tạm đóng đăng ký công khai.'},403);
    }
    await client.query('BEGIN');try{const user=await register(client,input),token=await identity.createSession(user.id);await client.query('COMMIT');return json({user:profile(user,true)},200,{'Set-Cookie':`kinnect_session=${token}; HttpOnly; Secure; SameSite=Strict; Path=/; Max-Age=604800`});}
    catch(error){await client.query('ROLLBACK');if(error.code==='23505')return json({error:'Tên đăng nhập đã được dùng.'},409);if(error.status)return json({error:error.message},error.status);throw error;}
   }
   const user=await identity.verify(typeof input?.username==='string'?input.username.trim().toLowerCase():null,input?.password);
   if(!user)return json({error:'Thông tin đăng nhập không đúng hoặc tài khoản không khả dụng.'},401);
   const has2fa=await hasUser2fa(client,user);
   if(has2fa&&env.KINNECT_DISABLE_2FA!=='1'){
    const totpCode=input?.totpCode??input?.otp??input?.code;
    if(!totpCode||!String(totpCode).trim())return json({error:'Nhập mã xác thực 2 lớp (2FA).',requires2fa:true},403);
    const ver=await verifyUser2fa(client,user.id,totpCode);
    if(ver.unavailable)return json({error:'Tài khoản đã bật xác thực 2 lớp (2FA). Vui lòng đăng nhập qua máy chủ chính.',requires2fa:true},403);
    if(!ver.ok)return json({error:'Mã xác thực 2 lớp không đúng.',requires2fa:true},401);
   }
   const token=await identity.createSession(user.id);
   return json({user:profile(user,true)},200,{'Set-Cookie':`kinnect_session=${token}; HttpOnly; Secure; SameSite=Strict; Path=/; Max-Age=604800`});
  }
  const user=await identity.authenticate(token);
  if(!user)return json({error:'Vui lòng đăng nhập.'},401);
  const avatarMatch=path.match(/^\/api\/users\/([A-Za-z0-9_-]+)\/(avatar|cover)$/);
  if(avatarMatch&&['GET','HEAD'].includes(request.method)){
   if(!env.MEDIA_BUCKET)return json({error:'Không tìm thấy ảnh.'},404);
   const key=`${avatarMatch[2]}s/${avatarMatch[1]}`;
   const obj=request.method==='HEAD'?await env.MEDIA_BUCKET.head(key):await env.MEDIA_BUCKET.get(key);
   if(!obj)return json({error:'Không tìm thấy ảnh.'},404);
   return new Response(request.method==='HEAD'?null:obj.body,{status:200,headers:{'Content-Type':obj.httpMetadata?.contentType||'image/jpeg','Content-Length':String(obj.size),'Cache-Control':'no-store','X-Content-Type-Options':'nosniff'}});
  }
  const postMediaMatch=path.match(/^\/api\/posts\/([A-Za-z0-9-]+)\/media$/);
  const shortVideoMatch=path.match(/^\/api\/shorts\/([A-Za-z0-9-]+)\/video$/);
  if((postMediaMatch||shortVideoMatch)&&['GET','HEAD'].includes(request.method)){
   if(!env.MEDIA_BUCKET)return json({error:'Không tìm thấy media.'},404);
   const allowed=postMediaMatch
    ?(await client.query(`SELECT 1 FROM kinnect_core.feed_snapshot s JOIN kinnect_core.users u ON u.id=s.author_id WHERE s.id=$1 AND s.hidden=0 AND u.suspended=0 AND NOT EXISTS(SELECT 1 FROM kinnect_core.blocks b WHERE (b.actor=$2 AND b.target=u.id) OR (b.target=$2 AND b.actor=u.id)) AND (s.visibility='public' OR s.author_id=$2 OR EXISTS(SELECT 1 FROM kinnect_core.follows f WHERE f.actor=$2 AND f.target=u.id)) LIMIT 1`,[postMediaMatch[1],user.id])).rows.length>0
    :(await client.query(`SELECT 1 FROM kinnect_core.video_snapshot s JOIN kinnect_core.users u ON u.id=s.author_id WHERE s.id=$1 AND s.hidden=0 AND u.suspended=0 AND NOT EXISTS(SELECT 1 FROM kinnect_core.blocks b WHERE (b.actor=$2 AND b.target=u.id) OR (b.target=$2 AND b.actor=u.id)) LIMIT 1`,[shortVideoMatch[1],user.id])).rows.length>0;
   if(!allowed)return json({error:'Không tìm thấy media.'},404);
   const key=postMediaMatch?`posts/${postMediaMatch[1]}`:`shorts/${shortVideoMatch[1]}`;
   const head=await env.MEDIA_BUCKET.head(key);
   if(!head)return json({error:'Không tìm thấy media.'},404);
   const total=Number(head.size||0);
   const ct=head.httpMetadata?.contentType||(shortVideoMatch?'video/mp4':'image/jpeg');
   const baseHeaders={'Content-Type':ct,'Accept-Ranges':'bytes','Cache-Control':'private, no-store','X-Content-Type-Options':'nosniff'};
   if(request.method==='HEAD')return new Response(null,{status:200,headers:{...baseHeaders,'Content-Length':String(total)}});
   const range=request.headers.get('Range');
   if(range){
    const m=range.trim().match(/^bytes=(\d*)-(\d*)$/);
    if(m&&(m[1]||m[2])){
     let start,end;
     if(!m[1]){
      const suffix=Number(m[2]);
      if(!Number.isSafeInteger(suffix)||suffix<=0||total<=0)return new Response(null,{status:416,headers:{...baseHeaders,'Content-Range':`bytes */${total}`}});
      start=Math.max(0,total-suffix);
      end=total-1;
     }else{
      start=Number(m[1]);
      end=m[2]?Math.min(Number(m[2]),total-1):total-1;
     }
     if(Number.isSafeInteger(start)&&Number.isSafeInteger(end)&&start>=0&&start<=end&&start<total){
      const obj=await env.MEDIA_BUCKET.get(key,{range:{offset:start,length:end-start+1}});
      if(!obj)return json({error:'Không tìm thấy media.'},404);
      return new Response(obj.body,{status:206,headers:{...baseHeaders,'Content-Range':`bytes ${start}-${end}/${total}`,'Content-Length':String(end-start+1)}});
     }
    }
    return new Response(null,{status:416,headers:{...baseHeaders,'Content-Range':`bytes */${total}`}});
   }
   const obj=await env.MEDIA_BUCKET.get(key);
   if(!obj)return json({error:'Không tìm thấy media.'},404);
   return new Response(obj.body,{status:200,headers:{...baseHeaders,'Content-Length':String(obj.size??total)}});
  }
  const feed=await basicFeed({request,env,client,user,json,runBackground});if(feed)return feed;
  const videos=await basicVideos({request,env,client,user,json,runBackground});if(videos)return videos;
  const directory=await basicDirectory({request,env,client,user,json,runBackground});if(directory)return directory;
  if(path==='/api/call-config'&&request.method==='GET')return json(await createCallConfig({env})());
  if((env.CHAT_POSTGRES_OPTIONS||env.CHAT_HYPERDRIVE)&&(/\/messages(?:\/|$)/.test(path)||['/api/groups','/api/conversations','/api/notifications'].includes(path)||path.startsWith('/api/groups/')||path.startsWith('/api/chat-attachments/')||path.startsWith('/api/chat-messages/')||path.startsWith('/api/chat-preferences/'))){
   stage='chat-postgres-connect';env=await chatEnvironment();
  }
  const attachmentRes=await serveChatAttachment({request,env,client,user,json});if(attachmentRes)return attachmentRes;
  const groupCallMatch=path.match(/^\/api\/groups\/([A-Za-z0-9-]+)\/call$/);
  if(groupCallMatch&&request.method==='GET'){
   const member=await env.CHAT_DB.prepare('SELECT user_id FROM chat_members WHERE conversation_id=? AND user_id=? AND left_at IS NULL').bind(groupCallMatch[1],user.id).first();
   if(!member)return json({error:'Không tìm thấy nhóm.'},404);
   if(!env.CALL_HUB)return json({active:false,groupId:groupCallMatch[1],mode:'audio',startedAt:null,participants:[]});
   const stub=env.CALL_HUB.get(env.CALL_HUB.idFromName('global-v1'));
   const stateRes=await stub.fetch(`https://call-hub/group-state?groupId=${encodeURIComponent(groupCallMatch[1])}&viewerId=${encodeURIComponent(user.id)}`);
   return json(await stateRes.json());
  }
  if((path==='/api/live/rooms'||path==='/api/live')&&request.method==='GET'){
   if(!env.CALL_HUB)return json({rooms:[]});
   const stub=env.CALL_HUB.get(env.CALL_HUB.idFromName('global-v1'));
   const res=await stub.fetch(`https://call-hub/live-rooms?viewerId=${encodeURIComponent(user.id)}`);
   return json(await res.json());
  }
  const commerce=await commerceRoute({request,client,user,json});if(commerce)return commerce;
  const nativeChat=await nativeChatRoute({request,env,client,user,json,runBackground});if(nativeChat)return nativeChat;
  const notifications=await notificationRoute({request,env,client,user,json});if(notifications)return notifications;
  if(path==='/'||path==='/api/cloud/ws'){
   if(request.method!=='GET'||request.headers.get('Upgrade')?.toLowerCase()!=='websocket')return json({error:'WebSocket required'},426);
   if(!env.CALL_HUB)return json({error:'Dịch vụ cuộc gọi chưa sẵn sàng.'},503);
   const hash=createHash('sha256').update(token).digest('hex');
   const result=await client.query('SELECT expires FROM kinnect_core.sessions WHERE token_hash=$1',[hash]);
   if(!result.rows.length)return json({error:'Vui lòng đăng nhập.'},401);
   const urow=(await client.query('SELECT id,name,username,profile FROM kinnect_core.users WHERE id=$1 AND suspended=0',[user.id])).rows[0];
   if(!urow)return json({error:'Vui lòng đăng nhập.'},401);
   const forwarded=new Headers(request.headers);
   forwarded.set('X-User-Id',urow.id);
   forwarded.set('X-User-Name',encodeURIComponent(urow.name||'Kinnect'));
   forwarded.set('X-User-Username',encodeURIComponent(urow.username||''));
   if(urow.profile?.avatar)forwarded.set('X-User-Avatar',`/api/users/${urow.id}/avatar`);
   forwarded.set('X-Session-Hash',hash);
   forwarded.set('X-Session-Expires',String(result.rows[0].expires));
   return await env.CALL_HUB.get(env.CALL_HUB.idFromName('global-v1')).fetch(new Request(request,{headers:forwarded}));
  }
  if(path==='/api/cloud/events'){
   if(request.method!=='GET'||request.headers.get('Upgrade')?.toLowerCase()!=='websocket')return json({error:'WebSocket required'},426);
   const hash=createHash('sha256').update(token).digest('hex');
   const result=await client.query('SELECT expires FROM kinnect_core.sessions WHERE token_hash=$1',[hash]);
   if(!result.rows.length)return json({error:'Vui lòng đăng nhập.'},401);
   const forwarded=new Headers(request.headers);forwarded.set('X-User-Id',user.id);forwarded.set('X-Session-Hash',hash);forwarded.set('X-Session-Expires',String(result.rows[0].expires));
   return await env.USER_EVENTS.get(env.USER_EVENTS.idFromName(user.id)).fetch(new Request(request,{headers:forwarded}));
  }
  const chat=await cloudChatRoute({request,env,client,user,json});if(chat)return chat;
  if(path==='/api/me'&&request.method==='GET'){const full=(await client.query('SELECT * FROM kinnect_core.users WHERE id=$1',[user.id])).rows[0];const blocked=(await client.query('SELECT target FROM kinnect_core.blocks WHERE actor=$1',[user.id])).rows.map(r=>r.target);return json({user:{...profile(full,true),blockedUserIds:blocked}});}
  if(path==='/api/me'&&request.method==='PATCH'){
   const raw=await request.text();if(raw.length>32768)return json({error:'Dữ liệu quá lớn.'},413);
   let b;try{b=JSON.parse(raw||'{}');}catch{return json({error:'Invalid JSON'},400);}
   const full=(await client.query('SELECT * FROM kinnect_core.users WHERE id=$1',[user.id])).rows[0];
   if(!full)return json({error:'Không tìm thấy tài khoản.'},404);
   const nextName=(typeof b.name==='string'&&b.name.trim())?b.name.trim().slice(0,60):full.name;
   const np={...(full.profile||{})};
   const strFields=[['bio','bio',500],['city','city',80],['gender','gender',60],['occupation','occupation',100],['school','school',100],['lookingFor','looking_for',300],['relationshipRole','relationship_role',60],['dmMode','dm_mode',20],['profileDob','profile_dob',30]];
   for(const [inKey,col,max]of strFields){if(typeof b[inKey]==='string')np[col]=b[inKey].trim().slice(0,max);}
   for(const [inKey,col]of [['age','age'],['height','height'],['weight','weight']]){if(b[inKey]!==undefined){const n=Number(b[inKey]);np[col]=Number.isFinite(n)&&n>0?Math.round(n):null;}}
   if(Array.isArray(b.interests))np.interests=b.interests.filter(x=>typeof x==='string').map(x=>x.trim()).filter(Boolean).slice(0,20);
   for(const [inKey,col]of [['discoverable','discoverable'],['identityPublic','identity_public'],['showActivity','show_activity'],['showDistance','show_distance'],['backgroundSync','background_sync']]){if(typeof b[inKey]==='boolean')np[col]=b[inKey]?1:0;}
   if(b.profileVisibility&&typeof b.profileVisibility==='object'&&!Array.isArray(b.profileVisibility))np.profile_visibility=b.profileVisibility;
   if(b.profileDetails&&typeof b.profileDetails==='object'&&!Array.isArray(b.profileDetails))np.profile_details=b.profileDetails;
   await client.query('UPDATE kinnect_core.users SET name=$2,profile=$3::jsonb WHERE id=$1',[user.id,nextName,JSON.stringify(np)]);
   const blocked=(await client.query('SELECT target FROM kinnect_core.blocks WHERE actor=$1',[user.id])).rows.map(r=>r.target);
   return json({ok:true,user:{...profile({...full,name:nextName,profile:np},true),blockedUserIds:blocked}});
  }
  if(path==='/api/devices/push'&&(request.method==='POST'||request.method==='DELETE')){
   const raw=await request.text();if(raw.length>4096)return json({error:'Dữ liệu quá lớn.'},413);
   let b;try{b=JSON.parse(raw||'{}');}catch{return json({error:'Invalid JSON'},400);}
   const kind=b?.kind;
   const rawToken=typeof b?.token==='string'?b.token.trim():'';
   const devToken=kind==='fcm'?rawToken:rawToken.toLowerCase();
   const isApple=['apns','voip'].includes(kind);
   const isFcm=kind==='fcm';
   if((!isApple&&!isFcm)||(isApple&&!isValidAppleToken(devToken))||(isFcm&&!isValidFcmToken(devToken))){
    return json({error:'Token đẩy không hợp lệ.'},400);
   }
   if(request.method==='DELETE')await unregisterPushDevice({client,env,userId:user.id,kind,token:devToken});
   else await registerPushDevice({client,env,userId:user.id,kind,token:devToken});
   return json({ok:true});
  }
  if(path==='/api/push/decline'&&request.method==='POST'){
   let b={};try{b=JSON.parse((await request.text())||'{}');}catch{}
   if(!env.CALL_HUB||typeof b?.callId!=='string'||!b.callId.trim())return json({ok:true});
   const stub=env.CALL_HUB.get(env.CALL_HUB.idFromName('global-v1'));
   await stub.fetch('https://call-hub/decline',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({callId:b.callId.trim(),userId:user.id})});
   return json({ok:true});
  }
  if(path==='/api/reports'&&request.method==='POST'){
   const raw=await request.text();if(raw.length>4096)return json({error:'Dữ liệu quá lớn.'},413);
   let b;try{b=JSON.parse(raw||'{}');}catch{return json({error:'JSON không hợp lệ.'},400);}
   const targetType=typeof b?.targetType==='string'?b.targetType.trim():'';
   const reason=typeof b?.reason==='string'?b.reason.trim().slice(0,500):'';
   const targetId=targetType==='app'?user.id:(typeof b?.targetId==='string'?b.targetId.trim():'');
   if(!['user','post','short','comment','story','message','group_message','app'].includes(targetType)||!targetId||!reason){
    return json({error:'Thiếu thông tin báo cáo hợp lệ.'},400);
   }
   try{
    const id=randomUUID();
    await client.query('INSERT INTO kinnect_core.reports(id,reporter,target_type,target_id,reason,created) VALUES($1,$2,$3,$4,$5,$6)',[id,user.id,targetType,targetId,reason,Date.now()]);
    return json({ok:true,id},201);
   }catch(err){
    if(err?.code==='42P01')return json({error:'Dịch vụ báo cáo cần máy chủ chính hoặc chưa khởi tạo bảng lưu trữ.'},503);
    throw err;
   }
  }
  if(path==='/api/me/location'&&request.method==='PATCH'){
   const raw=await request.text();if(raw.length>1024)return json({error:'Too large'},413);
   let b;try{b=JSON.parse(raw||'{}');}catch{return json({error:'Invalid JSON'},400);}
   if(typeof b?.enabled!=='boolean')return json({error:'Trạng thái vị trí không hợp lệ.'},400);
   const enabled=b.enabled;
   let upd;
   if(enabled){
    const rawLat=b.latitude,rawLng=b.longitude;
    const validRaw=rawLat!==null&&rawLat!==undefined&&rawLat!==''&&rawLng!==null&&rawLng!==undefined&&rawLng!=='';
    const lat=Number(rawLat),lng=Number(rawLng);
    if(!validRaw||!Number.isFinite(lat)||!Number.isFinite(lng)||Math.abs(lat)>90||Math.abs(lng)>180){
     return json({error:'Tọa độ vị trí không hợp lệ.'},400);
    }
    const qLat=Math.round(lat/0.045)*0.045,qLng=Math.round(lng/0.045)*0.045;
    const patch=JSON.stringify({nearby_enabled:true,latitude:qLat,longitude:qLng,location_at:Date.now()});
    upd=(await client.query("UPDATE kinnect_core.users SET profile=COALESCE(profile,'{}'::jsonb)||$2::jsonb WHERE id=$1 RETURNING *",[user.id,patch])).rows[0];
   }else{
    upd=(await client.query("UPDATE kinnect_core.users SET profile=(COALESCE(profile,'{}'::jsonb)-'latitude'-'longitude'-'location_at')||'{\"nearby_enabled\":false}'::jsonb WHERE id=$1 RETURNING *",[user.id])).rows[0];
   }
   if(!upd)return json({error:'Không tìm thấy tài khoản.'},404);
   const blocked=(await client.query('SELECT target FROM kinnect_core.blocks WHERE actor=$1',[user.id])).rows.map(r=>r.target);
   return json({ok:true,user:{...profile(upd,true),blockedUserIds:blocked}});
  }
  if((path==='/api/me/avatar'||path==='/api/me/cover')&&request.method==='POST'){
   if(!env.MEDIA_BUCKET)return json({error:'Kho lưu trữ ảnh (R2) chưa được cấu hình.'},503);
   const raw=await request.text();if(raw.length>2*1024*1024)return json({error:'Ảnh quá lớn (tối đa 1,5 MB).'},413);
   let b;try{b=JSON.parse(raw||'{}');}catch{return json({error:'Invalid JSON'},400);}
   const dataUrl=typeof b?.data==='string'?b.data.trim():'';
   const m=dataUrl.match(/^data:(image\/(?:jpeg|jpg|png|webp));base64,([A-Za-z0-9+/=]+)$/i);
   if(!m)return json({error:'Định dạng ảnh không hợp lệ.'},400);
   const contentType=m[1].toLowerCase()==='image/jpg'?'image/jpeg':m[1].toLowerCase();
   const bin=atob(m[2]);const bytes=new Uint8Array(bin.length);
   for(let i=0;i<bin.length;i++)bytes[i]=bin.charCodeAt(i);
   if(!bytes.length||bytes.length>1572864)return json({error:'Ảnh vượt quá 1,5 MB.'},413);
   const kind=path==='/api/me/avatar'?'avatar':'cover';
   await env.MEDIA_BUCKET.put(`${kind}s/${user.id}`,bytes,{httpMetadata:{contentType}});
   const full=(await client.query('SELECT * FROM kinnect_core.users WHERE id=$1',[user.id])).rows[0];
   if(!full)return json({error:'Không tìm thấy tài khoản.'},404);
   const ver=Date.now();
   const nextProfile={...(full.profile||{}),[kind]:1,[`${kind}_v`]:ver};
   await client.query('UPDATE kinnect_core.users SET profile=$2::jsonb WHERE id=$1',[user.id,JSON.stringify(nextProfile)]);
   const blocked=(await client.query('SELECT target FROM kinnect_core.blocks WHERE actor=$1',[user.id])).rows.map(r=>r.target);
   return json({ok:true,user:{...profile({...full,profile:nextProfile},true),blockedUserIds:blocked}});
  }
  if(path==='/api/wallet'&&request.method==='GET'){
   const walletState=await createPostgresWallet({client}).state(user.id);
   const econRow=(await client.query('SELECT data FROM kinnect_core.economy_config WHERE id=1')).rows[0];
   const econ={...DEFAULT_ECONOMY,...(econRow?.data||{})};
   const coinPacks=(econ.showCoinPacks!==false?(econ.coinPacks||[]):[]).map(coins=>({id:'coins_'+coins,playProductId:'kinnect_coins_'+coins,coins,referenceVnd:coins*econ.vndPerCoin}));
   return json({...walletState,balance:walletState.giftedCoins+walletState.purchasedCoins,coins:walletState.giftedCoins+walletState.purchasedCoins,trialCoins:walletState.giftedCoins,vndPerCoin:econ.vndPerCoin,playBillingReady:false,coinPacks,entries:[],withdrawals:[]});
  }
  if(path==='/api/logout'&&request.method==='POST'){
   const tokenHash=createHash('sha256').update(token).digest('hex');await client.query('DELETE FROM kinnect_core.sessions WHERE token_hash=$1',[tokenHash]);
   try{
    await Promise.all([
     env.USER_EVENTS?.get(env.USER_EVENTS.idFromName(user.id)).fetch('https://events/revoke',{method:'POST',body:JSON.stringify({tokenHash})}),
     revokeCallHubSession(env,tokenHash)
    ]);
   }catch{}
   return json({ok:true},200,{'Set-Cookie':'kinnect_session=; HttpOnly; Secure; SameSite=Strict; Path=/; Max-Age=0'});
  }
  return json({error:'Method not allowed'},405);
 }catch(error){const message=String(error.message||'').toLowerCase();return json({error:'Máy chủ tạm thời chưa phản hồi. Vui lòng thử lại.',diagnostic:{stage,code:/^[A-Z0-9_]{2,60}$/.test(error.code||'')?error.code:'INTERNAL',category:message.includes('not implemented')?'not-implemented':message.includes('cert')?'certificate':message.includes('timeout')?'timeout':message.includes('terminated')?'terminated':message.includes('password')?'password':message.includes('tls')?'tls':message.includes('ca')?'ca':message.includes('ssl')?'ssl':'other',name:error.name}},503);}
 finally{
  const closeClients=async()=>{
   if(bgTasks.length)await Promise.allSettled(bgTasks);
   if(chatClient)await chatClient.end().catch(()=>{});
   await client.end().catch(()=>{});
  };
  if(bgTasks.length&&typeof ctx?.waitUntil==='function')ctx.waitUntil(closeClients());
  else await closeClients();
 }
},async scheduled(event,env,ctx){
 const ping=async connStr=>{
  if(!connStr)return;
  const c=new pg.Client({connectionString:connStr,connectionTimeoutMillis:10000,query_timeout:10000});
  try{await c.connect();await c.query('SELECT 1');}finally{await c.end().catch(()=>{});}
 };
 ctx.waitUntil(Promise.allSettled([
  ping(env.HYPERDRIVE?.connectionString),
  env.CHAT_HYPERDRIVE?.connectionString?ping(env.CHAT_HYPERDRIVE.connectionString):Promise.resolve()
 ]));
}};
