import pg from 'pg';
import {createHash,randomUUID} from 'node:crypto';
import {createPostgresChatAdapter} from '../lib/postgres-chat-adapter.js';
import {createCloudChatRepository} from '../lib/cloud-chat-repository.js';
import {isFcmConfigured,isValidFcmToken,sendFcmCall,sendFcmCallEnded,sendFcmSocialNotification} from './firebase-push.js';

const MAX_GROUP_CALL_PARTICIPANTS=8;
const RING_TIMEOUT_MS=45000;
const RECONNECT_GRACE_MS=45000;
const SESSION_SWEEP_MS=60000;
const MAX_WS_MESSAGE_BYTES=131072;

const pairId=(a,b)=>'dm-'+createHash('sha256').update(JSON.stringify([a,b].sort())).digest('hex').slice(0,32);
const blockPairKey=(a,b)=>a<b?`${a}:${b}`:`${b}:${a}`;

const SQL={
 conversationKind:'SELECT kind FROM chat_conversations WHERE id=?',
 memberCheck:'SELECT user_id FROM chat_members WHERE conversation_id=? AND user_id=? AND left_at IS NULL',
 members:'SELECT user_id FROM chat_members WHERE conversation_id=? AND left_at IS NULL',
 otherMembers:'SELECT user_id FROM chat_members WHERE conversation_id=? AND user_id<>? AND left_at IS NULL',
 convById:'SELECT * FROM chat_conversations WHERE id=?',
 createDirect:`INSERT INTO chat_conversations(id,kind,direct_pair,name,created_by,created_at) VALUES(?,'direct',?,'',?,?) ON CONFLICT(id) DO NOTHING`,
 addMember:`INSERT INTO chat_members(conversation_id,user_id,role,joined_at) VALUES(?,?,?,?) ON CONFLICT(conversation_id,user_id) DO NOTHING`,
 revealAll:`UPDATE chat_preferences SET hidden=0,unread=0 WHERE conversation_id=? AND user_id IN(SELECT user_id FROM chat_members WHERE conversation_id=? AND left_at IS NULL)`
};

function sendJson(ws,payload){
 try{ws.send(JSON.stringify(payload));}catch{}
}

export class CallHub {
 constructor(ctx,env){
  this.ctx=ctx;
  this.env=env;
  this._loaded=false;
  this.calls=new Map();
  this.groupRooms=new Map();
  this.liveRooms=new Map();
  this.typingAt=new Map();
  this.pushDevices=new Map();
 }

 getMeta(ws){
  try{return ws.deserializeAttachment()||{};}catch{return {};}
 }

 setMeta(ws,patch){
  const next={...this.getMeta(ws),...patch};
  try{ws.serializeAttachment(next);}catch{}
  return next;
 }

 allSockets(){
  try{return this.ctx.getWebSockets()||[];}catch{return [];}
 }

 liveSockets(now=Date.now()){
  return this.allSockets().filter(ws=>{
   const m=this.getMeta(ws);
   return m.peerId&&m.userId&&(!m.expires||m.expires>now);
  });
 }

 socketByPeer(peerId,now=Date.now()){
  if(!peerId)return null;
  for(const ws of this.liveSockets(now)){
   if(this.getMeta(ws).peerId===peerId)return ws;
  }
  return null;
 }

 socketsByUser(userId,now=Date.now()){
  if(!userId)return [];
  return this.liveSockets(now).filter(ws=>this.getMeta(ws).userId===userId);
 }

 async withIdentity(fn){
  if(!this.env.PC_POSTGRES_OPTIONS&&!this.env.HYPERDRIVE)return null;
  const client=new pg.Client(this.env.PC_POSTGRES_OPTIONS||{connectionString:this.env.HYPERDRIVE.connectionString,connectionTimeoutMillis:10000,query_timeout:10000});
  try{
   await client.connect();
   return await fn(client);
  }finally{
   await client.end().catch(()=>{});
  }
 }

 async withChatDb(fn){
  if(this.env.CHAT_POSTGRES_OPTIONS||this.env.CHAT_HYPERDRIVE){
   const chatClient=new pg.Client(this.env.CHAT_POSTGRES_OPTIONS||{connectionString:this.env.CHAT_HYPERDRIVE.connectionString,connectionTimeoutMillis:10000,query_timeout:10000});
   try{
    await chatClient.connect();
    return await fn(createPostgresChatAdapter(chatClient));
   }finally{
    await chatClient.end().catch(()=>{});
   }
  }
  if(this.env.CHAT_DB)return await fn(this.env.CHAT_DB);
  return null;
 }

 async ensureLoaded(){
  if(this._loaded)return;
  this._loaded=true;
  if(!this.ctx.storage)return;
  const [savedCalls,savedRooms,savedPush]=await Promise.all([
   this.ctx.storage.get('calls'),
   this.ctx.storage.get('groupRooms'),
   this.ctx.storage.get('pushDevices')
  ]);
  if(Array.isArray(savedPush)){
   for(const entry of savedPush){
    if(entry&&entry.userId&&entry.kind&&entry.token){
     this.pushDevices.set(`${entry.kind}:${entry.token}`,entry);
    }
   }
  }
  if(Array.isArray(savedCalls)){
   for(const c of savedCalls){
    if(c&&c.id)this.calls.set(c.id,{...c,targetPeerIds:Array.isArray(c.targetPeerIds)?c.targetPeerIds:[],reconnectDeadlines:c.reconnectDeadlines&&typeof c.reconnectDeadlines==='object'?c.reconnectDeadlines:{}});
   }
  }
  const activePeers=new Set(this.allSockets().map(ws=>this.getMeta(ws).peerId).filter(Boolean));
  if(Array.isArray(savedRooms)){
   for(const r of savedRooms){
    if(!r||!r.groupId)continue;
    const members=new Map();
    for(const entry of r.members||[]){
     if(entry&&entry.peerId&&activePeers.has(entry.peerId))members.set(entry.peerId,entry);
    }
    if(members.size){
     this.groupRooms.set(r.groupId,{
      groupId:r.groupId,
      mode:r.mode==='video'?'video':'audio',
      startedAt:Number(r.startedAt)||Date.now(),
      members,
      memberUserIds:Array.isArray(r.memberUserIds)?r.memberUserIds:[],
      blockedUserPairs:new Set(Array.isArray(r.blockedUserPairs)?r.blockedUserPairs:[])
     });
    }
   }
  }
 }

 async persistAndSchedule(){
  if(!this.ctx.storage)return;
  const callsArr=[...this.calls.values()];
  const roomsArr=[...this.groupRooms.values()].map(r=>({
   groupId:r.groupId,
   mode:r.mode,
   startedAt:r.startedAt,
   members:[...r.members.values()],
   memberUserIds:r.memberUserIds||[],
   blockedUserPairs:[...r.blockedUserPairs]
  }));
  if(callsArr.length||roomsArr.length){
   await this.ctx.storage.put({calls:callsArr,groupRooms:roomsArr});
  }else{
   await this.ctx.storage.delete(['calls','groupRooms']).catch(()=>{});
  }
  const now=Date.now();
  let nextAt=Infinity;
  for(const c of this.calls.values()){
   if(!c.acceptedPeerId&&c.ringDeadline)nextAt=Math.min(nextAt,c.ringDeadline);
   for(const deadline of Object.values(c.reconnectDeadlines||{}))nextAt=Math.min(nextAt,deadline);
  }
  if(this.allSockets().length)nextAt=Math.min(nextAt,now+SESSION_SWEEP_MS);
  if(Number.isFinite(nextAt)&&typeof this.ctx.storage.setAlarm==='function'){
   await this.ctx.storage.setAlarm(Math.max(now+250,nextAt));
  }
 }

 inDirectCall(userId){
  for(const c of this.calls.values()){
   if(c.callerUserId===userId||c.targetId===userId)return true;
  }
  return false;
 }

 inGroupCall(userId){
  for(const room of this.groupRooms.values()){
   for(const entry of room.members.values()){
    if(entry.userId===userId)return true;
   }
  }
  return false;
 }

 isBusy(userId){
  return this.inDirectCall(userId)||this.inGroupCall(userId);
 }

 serializeLiveRoom(room){
  const viewers=Math.max(0,room.memberPeerIds.size-1);
  return {
   id:room.id,
   title:room.title,
   liveMode:room.mode||'chat',
   gameTitle:room.gameTitle||'',
   comments:room.comments!==false,
   host:room.hostName,
   hostId:room.hostUserId,
   avatar:room.hostAvatar||null,
   viewers,
   started:room.created
  };
 }

 listLiveRooms(viewerId=null){
  const out=[];
  for(const room of this.liveRooms.values()){
   out.push(this.serializeLiveRoom(room));
  }
  out.sort((a,b)=>b.viewers-a.viewers||b.started-a.started);
  return out;
 }

 broadcastLiveRoom(room,payload,excludePeerId=null){
  for(const pid of room.memberPeerIds){
   if(excludePeerId&&pid===excludePeerId)continue;
   const ws=this.socketByPeer(pid);
   if(ws)sendJson(ws,payload);
  }
 }

 broadcastLiveListing(){
  const rooms=this.listLiveRooms();
  for(const ws of this.liveSockets()){
   sendJson(ws,{type:'rooms',rooms});
  }
 }

 leaveLiveRoom(ws){
  const meta=this.getMeta(ws);
  const roomId=meta.liveRoomId;
  if(!roomId)return;
  this.setMeta(ws,{liveRoomId:null});
  const room=this.liveRooms.get(roomId);
  if(!room)return;
  room.memberPeerIds.delete(meta.peerId);
  if(room.hostPeerId===meta.peerId){
   this.liveRooms.delete(roomId);
   this.broadcastLiveRoom(room,{type:'ended',room:roomId});
   this.broadcastLiveListing();
   return;
  }
  const hostWs=this.socketByPeer(room.hostPeerId);
  if(hostWs)sendJson(hostWs,{type:'peer-left',id:meta.peerId});
  const viewers=Math.max(0,room.memberPeerIds.size-1);
  this.broadcastLiveRoom(room,{type:'count',room:roomId,viewers});
  this.broadcastLiveListing();
 }

 async handleLiveMessage(ws,meta,m){
  const type=String(m.type||'');
  if(!['create','join','leave','chat','signal','viewers','live-reaction','heart'].includes(type))return false;
  const sendErr=message=>sendJson(ws,{type:'error',message});

  if(type==='create'){
   if(meta.liveRoomId||this.isBusy(meta.userId)){sendErr('Hãy rời phòng hoặc cuộc gọi hiện tại trước.');return true;}
   const room={
    id:randomUUID(),
    title:typeof m.title==='string'?m.title.trim().slice(0,100):'',
    mode:m.liveMode==='game'?'game':'chat',
    gameTitle:typeof m.gameTitle==='string'?m.gameTitle.trim().slice(0,80):'',
    comments:m.comments!==false,
    hostPeerId:meta.peerId,
    hostUserId:meta.userId,
    hostName:meta.name||'Kinnect',
    hostAvatar:meta.avatar||null,
    memberPeerIds:new Set([meta.peerId]),
    chatHistory:[],
    created:Date.now()
   };
   this.liveRooms.set(room.id,room);
   this.setMeta(ws,{liveRoomId:room.id});
   sendJson(ws,{type:'joined',multiGuest:false,role:'host',history:[],room:this.serializeLiveRoom(room)});
   this.broadcastLiveListing();
   return true;
  }

  if(type==='join'){
   const room=this.liveRooms.get(m.room);
   if(!room){sendErr('Phòng đã kết thúc.');return true;}
   if(meta.liveRoomId||this.isBusy(meta.userId)){sendErr('Hãy rời phòng hoặc cuộc gọi hiện tại trước.');return true;}
   const blocked=await this.withIdentity(async client=>{
    const rows=(await client.query('SELECT 1 FROM kinnect_core.blocks WHERE (actor=$1 AND target=$2) OR (actor=$2 AND target=$1) LIMIT 1',[meta.userId,room.hostUserId])).rows;
    return rows.length>0;
   });
   if(blocked){sendErr('Không thể tham gia phòng này.');return true;}
   if(room.memberPeerIds.size>=7){sendErr('Phòng Live đã đủ 6 người xem.');return true;}
   room.memberPeerIds.add(meta.peerId);
   this.setMeta(ws,{liveRoomId:room.id});
   sendJson(ws,{type:'joined',multiGuest:false,role:'viewer',room:this.serializeLiveRoom(room),host:room.hostPeerId,hostUserId:room.hostUserId,history:room.chatHistory});
   const hostWs=this.socketByPeer(room.hostPeerId);
   if(hostWs)sendJson(hostWs,{type:'peer',id:meta.peerId});
   const viewers=Math.max(0,room.memberPeerIds.size-1);
   this.broadcastLiveRoom(room,{type:'count',room:room.id,viewers});
   this.broadcastLiveListing();
   return true;
  }

  if(type==='leave'){
   this.leaveLiveRoom(ws);
   return true;
  }

  const room=meta.liveRoomId?this.liveRooms.get(meta.liveRoomId):null;
  if(!room){sendErr('Bạn chưa tham gia phòng.');return true;}

  if(type==='viewers'){
   const users=[];
   const seen=new Set();
   for(const pid of room.memberPeerIds){
    if(pid===room.hostPeerId)continue;
    const peerWs=this.socketByPeer(pid);
    if(!peerWs)continue;
    const pm=this.getMeta(peerWs);
    if(!pm.userId||seen.has(pm.userId))continue;
    seen.add(pm.userId);
    users.push({id:pm.userId,name:pm.name||'Kinnect',username:pm.username||'',avatar:pm.avatar||null});
   }
   sendJson(ws,{type:'viewers',room:room.id,users});
   return true;
  }

  if(type==='chat'){
   if(room.comments===false&&meta.peerId!==room.hostPeerId){sendErr('Bình luận đã tắt.');return true;}
   const text=typeof m.text==='string'?m.text.trim().slice(0,500):'';
   if(!text)return true;
   const msg={type:'chat',id:randomUUID(),roomId:room.id,name:meta.name||'Kinnect',senderId:meta.userId,text,created:Date.now()};
   room.chatHistory.push(msg);
   if(room.chatHistory.length>200)room.chatHistory.splice(0,room.chatHistory.length-200);
   this.broadcastLiveRoom(room,msg);
   return true;
  }

  if(type==='live-reaction'||type==='heart'){
   this.broadcastLiveRoom(room,{type:'live-reaction',room:room.id,kind:m.kind||'heart',senderId:meta.userId,name:meta.name||'Kinnect'});
   return true;
  }

  if(type==='signal'){
   const targetWs=this.socketByPeer(m.to);
   if(!targetWs||!room.memberPeerIds.has(m.to)||targetWs===ws)return true;
   if(m.description&&['offer','answer'].includes(m.description.type)&&typeof m.description.sdp==='string'&&m.description.sdp.length<100000){
    sendJson(targetWs,{type:'signal',from:meta.peerId,revision:0,description:m.description});
   }else if(m.candidate&&typeof m.candidate==='object'){
    sendJson(targetWs,{type:'signal',from:meta.peerId,revision:0,candidate:m.candidate});
   }
   return true;
  }

  return true;
 }

 pushToUsers(userIds,events){
  const targetIds=new Set((userIds||[]).filter(Boolean));
  if(!targetIds.size)return;
  const payloads=(Array.isArray(events)?events:[events]).filter(Boolean);
  for(const ws of this.liveSockets()){
   const m=this.getMeta(ws);
   if(!targetIds.has(m.userId))continue;
   for(const ev of payloads){
    sendJson(ws,typeof ev==='string'?{type:ev}:ev);
   }
  }
 }

 async recordCallEvent(callerId,recipientId,mode,result,duration=0){
  try{
   const callName=mode==='audio'?'thoại':'video';
   const outcome=result==='ended'
    ?'· '+String(Math.floor(duration/60)).padStart(2,'0')+':'+String(duration%60).padStart(2,'0')
    :(result==='declined'?'bị từ chối':'nhỡ');
   const body=`Cuộc gọi ${callName} ${outcome}.`;
   const convId=pairId(callerId,recipientId);
   const now=Date.now();
   let messageId=null;
   await this.withChatDb(async db=>{
    const existing=await db.prepare(SQL.convById).bind(convId).first();
    if(!existing){
     await db.batch([
      db.prepare(SQL.createDirect).bind(convId,JSON.stringify([callerId,recipientId].sort()),callerId,now),
      db.prepare(SQL.addMember).bind(convId,callerId,'member',0),
      db.prepare(SQL.addMember).bind(convId,recipientId,'member',0)
     ]);
    }
    const repo=createCloudChatRepository({db,authorize:async()=>true,clock:()=>now});
    const msg=await repo.send({actor:callerId,conversationId:convId,nonce:'call_'+randomUUID().replace(/-/g,''),body,kind:'system'});
    messageId=msg.id;
    await db.prepare(SQL.revealAll).bind(convId,convId).run();
   });
   if(result==='missed'){
    let callerRow=null;
    await this.withIdentity(async client=>{
     const notifId='missed_'+randomUUID().replace(/-/g,'').slice(0,24);
     await client.query(
      `INSERT INTO kinnect_core.notifications(id,user_id,actor,kind,ref,seen,created)
       SELECT $1,$2,$3,'missed_call',$4,0,$5 FROM kinnect_core.users u
       WHERE u.id=$2 AND u.suspended=0 AND NOT EXISTS(SELECT 1 FROM kinnect_core.blocks b WHERE (b.actor=$2 AND b.target=$3) OR (b.actor=$3 AND b.target=$2))
       ON CONFLICT(id) DO NOTHING`,
      [notifId,recipientId,callerId,messageId||convId,now]
     );
     callerRow=(await client.query('SELECT id,name,username,profile FROM kinnect_core.users WHERE id=$1',[callerId])).rows[0]||null;
    });
    const missedTokens=await this.getTargetFcmTokens(recipientId);
    if(missedTokens.length&&isFcmConfigured(this.env)){
     await sendFcmSocialNotification({
      env:this.env,
      userId:recipientId,
      actor:callerRow||{id:callerId,name:'Kinnect'},
      kind:'missed_call',
      ref:messageId||convId,
      created:now,
      tokens:missedTokens
     }).catch(()=>{});
    }
   }
   this.pushToUsers([callerId,recipientId],result==='missed'?['conversations-changed','notifications-changed']:['conversations-changed']);
  }catch{
   // Call outcome logging is best-effort and must never break active signaling.
  }
 }

 async getTargetFcmTokens(userId){
  const tokens=new Set();
  for(const entry of this.pushDevices.values()){
   if(entry.userId===userId&&entry.kind==='fcm'&&isValidFcmToken(entry.token))tokens.add(entry.token);
  }
  try{
   const pgTokens=await this.withIdentity(async client=>{
    try{
     return (await client.query("SELECT token FROM kinnect_core.push_devices WHERE user_id=$1 AND kind='fcm'",[userId])).rows.map(r=>r.token);
    }catch(err){
     if(err?.code==='42P01'||err?.code==='42501')return [];
     throw err;
    }
   });
   for(const t of pgTokens||[]){
    if(isValidFcmToken(t))tokens.add(t);
   }
  }catch{}
  return [...tokens];
 }

 async finishCall(call,reason){
  if(!call||!this.calls.delete(call.id))return;
  const peerIds=new Set([call.callerPeerId,call.acceptedPeerId,...(call.targetPeerIds||[])].filter(Boolean));
  for(const pid of peerIds){
   const ws=this.socketByPeer(pid);
   if(ws)sendJson(ws,{type:'call-ended',callId:call.id,requestId:call.requestId||'',reason});
  }
  if(call.pushed){
   call.pushed=false;
   const tokens=await this.getTargetFcmTokens(call.targetId);
   await sendFcmCallEnded({env:this.env,targetId:call.targetId,call,reason:call.acceptedAt?'answered':reason,callerInfo:call.callerInfo,tokens}).catch(()=>{});
  }
  if(call.acceptedAt){
   const duration=Math.max(1,Math.floor((Date.now()-call.acceptedAt)/1000));
   await this.recordCallEvent(call.callerUserId,call.targetId,call.mode,'ended',duration);
  }
  await this.persistAndSchedule();
 }

 serializeGroupState(room,viewerId=null){
  if(!room||!room.members.size){
   return {active:false,groupId:room?.groupId||'',mode:'audio',startedAt:null,participants:[]};
  }
  const participants=[];
  for(const entry of room.members.values()){
   if(viewerId&&entry.userId!==viewerId&&room.blockedUserPairs.has(blockPairKey(viewerId,entry.userId)))continue;
   participants.push({
    peerId:entry.peerId,
    userId:entry.userId,
    name:entry.name,
    username:entry.username||'',
    avatar:entry.avatar||null,
    muted:!!entry.muted,
    video:!!entry.video
   });
  }
  if(!participants.length){
   return {active:false,groupId:room.groupId,mode:'audio',startedAt:null,participants:[]};
  }
  return {active:true,groupId:room.groupId,mode:room.mode,startedAt:room.startedAt,participants};
 }

 broadcastGroupState(groupId,memberIds=null){
  const room=this.groupRooms.get(groupId);
  const recipients=new Set(memberIds||room?.memberUserIds||[]);
  if(!recipients.size&&room){
   for(const e of room.members.values())recipients.add(e.userId);
  }
  for(const ws of this.liveSockets()){
   const m=this.getMeta(ws);
   if(!recipients.has(m.userId))continue;
   const state=room?this.serializeGroupState(room,m.userId):{active:false,groupId,mode:'audio',startedAt:null,participants:[]};
   sendJson(ws,{type:'group-call-state',...state});
  }
 }

 async leaveGroupCall(ws){
  const meta=this.getMeta(ws);
  const groupId=meta.groupCallId;
  if(!groupId)return;
  this.setMeta(ws,{groupCallId:null});
  const room=this.groupRooms.get(groupId);
  if(!room)return;
  if(!room.members.delete(meta.peerId))return;
  for(const entry of room.members.values()){
   if(room.blockedUserPairs.has(blockPairKey(meta.userId,entry.userId)))continue;
   const peerWs=this.socketByPeer(entry.peerId);
   if(peerWs)sendJson(peerWs,{type:'group-call-peer-left',groupId,peerId:meta.peerId,userId:meta.userId});
  }
  const memberIds=room.memberUserIds;
  if(!room.members.size)this.groupRooms.delete(groupId);
  this.broadcastGroupState(groupId,memberIds);
  await this.persistAndSchedule();
 }

 async handleCallMessage(ws,meta,m){
  const type=String(m.type||'');
  if(!type.startsWith('call-'))return false;

  if(type==='call-start'){
   const targetId=typeof (m.to||m.targetUserId||m.peerId)==='string'?(m.to||m.targetUserId||m.peerId).trim():'';
   const reqId=typeof (m.requestId||m.callId)==='string'?(m.requestId||m.callId).slice(0,100):'';
   const mode=m.mode==='audio'?'audio':'video';
   const reject=reason=>sendJson(ws,{type:'call-ended',requestId:reqId,reason});

   if(!targetId||targetId===meta.userId){reject('unavailable');return true;}
   const permission=await this.withIdentity(async client=>{
    const rows=(await client.query('SELECT id,name,username,suspended,profile FROM kinnect_core.users WHERE id=ANY($1::text[])',[[meta.userId,targetId]])).rows;
    const caller=rows.find(r=>r.id===meta.userId);
    const target=rows.find(r=>r.id===targetId);
    if(!caller||caller.suspended!==0||!target||target.suspended!==0)return {ok:false,reason:'unavailable'};
    const blocked=(await client.query('SELECT 1 FROM kinnect_core.blocks WHERE (actor=$1 AND target=$2) OR (actor=$2 AND target=$1) LIMIT 1',[meta.userId,targetId])).rows.length>0;
    if(blocked)return {ok:false,reason:'unavailable'};
    const dmMode=target.profile?.dm_mode||'everyone';
    if(dmMode==='nobody')return {ok:false,reason:'unavailable'};
    if(dmMode==='friends'){
     const pair=[meta.userId,targetId].sort();
     const friends=(await client.query("SELECT 1 FROM kinnect_core.friendships WHERE low_id=$1 AND high_id=$2 AND status='accepted'",pair)).rows.length>0;
     if(!friends)return {ok:false,reason:'unavailable'};
    }
    const sessRows=(await client.query('SELECT token_hash FROM kinnect_core.sessions WHERE user_id=$1 AND expires>$2',[targetId,Date.now()])).rows;
    return {ok:true,caller,activeTargetHashes:new Set(sessRows.map(r=>r.token_hash))};
   });
   if(permission&&!permission.ok){reject(permission.reason);return true;}
   if(this.isBusy(meta.userId)||this.isBusy(targetId)){reject('busy');return true;}

   const activeHashes=permission?.activeTargetHashes;
   const candidateTargets=this.socketsByUser(targetId).filter(s=>this.getMeta(s).peerId!==meta.peerId);
   const targets=[];
   for(const s of candidateTargets){
    const mTarget=this.getMeta(s);
    if(activeHashes&&(!mTarget.tokenHash||!activeHashes.has(mTarget.tokenHash))){
     await this.handleDisconnect(s);
     try{s.close(4401,'Session ended');}catch{}
     continue;
    }
    targets.push(s);
   }
   const targetPushTokens=await this.getTargetFcmTokens(targetId);
   const pushable=targetPushTokens.length>0&&isFcmConfigured(this.env);
   if(!targets.length&&!pushable){
    await this.recordCallEvent(meta.userId,targetId,mode,'missed');
    reject('unavailable');
    return true;
   }

   const anyTargetVisible=targets.some(s=>this.getMeta(s).visible);
   const shouldPush=pushable&&(!targets.length||!anyTargetVisible);
   const safeCallId=typeof m.callId==='string'&&/^[A-Za-z0-9_-]{6,80}$/.test(m.callId)&&!this.calls.has(m.callId)?m.callId:randomUUID();
   const callerInfo={
    id:meta.userId,
    name:permission?.caller?.name||meta.name||'Kinnect',
    username:permission?.caller?.username||meta.username||'',
    avatar:permission?.caller?.profile?.avatar?`/api/users/${meta.userId}/avatar`:(meta.avatar||null)
   };
   const call={
    id:safeCallId,
    callerUserId:meta.userId,
    callerPeerId:meta.peerId,
    callerInfo,
    targetId,
    requestId:reqId,
    targetPeerIds:targets.map(s=>this.getMeta(s).peerId),
    acceptedPeerId:null,
    acceptedAt:null,
    pushed:shouldPush,
    mode,
    ringDeadline:Date.now()+RING_TIMEOUT_MS,
    reconnectDeadlines:{}
   };
   this.calls.set(call.id,call);
   await this.persistAndSchedule();

   sendJson(ws,{type:'call-ringing',callId:call.id,requestId:call.requestId});
   for(const targetWs of targets){
    sendJson(targetWs,{type:'call-incoming',callId:call.id,mode:call.mode,from:callerInfo});
   }
   if(shouldPush){
    await sendFcmCall({env:this.env,targetId,call,callerInfo,tokens:targetPushTokens}).catch(()=>{});
   }
   return true;
  }

  if(type==='call-cancel'){
   const pending=[...this.calls.values()].find(c=>c.callerUserId===meta.userId&&(c.id===m.callId||(c.requestId&&c.requestId===(m.requestId||m.callId))));
   if(pending){
    const known=pending.callerPeerId===meta.peerId;
    await this.finishCall(pending,'ended');
    if(!known)sendJson(ws,{type:'call-ended',callId:pending.id,requestId:pending.requestId,reason:'ended'});
   }
   return true;
  }

  const call=this.calls.get(m.callId||m.id);
  if(!call)return true;

  if(type==='call-end'&&(meta.userId===call.callerUserId||(meta.userId===call.targetId&&(meta.peerId===call.acceptedPeerId||call.reconnectDeadlines?.[meta.userId])))){
   const known=call.callerPeerId===meta.peerId||call.targetPeerIds.includes(meta.peerId)||call.acceptedPeerId===meta.peerId;
   await this.finishCall(call,'ended');
   if(!known)sendJson(ws,{type:'call-ended',callId:call.id,requestId:call.requestId,reason:'ended'});
   return true;
  }

  if((type==='call-decline'||type==='call-reject')&&!call.acceptedPeerId&&meta.userId===call.targetId){
   await this.recordCallEvent(call.callerUserId,call.targetId,call.mode,'declined');
   await this.finishCall(call,'declined');
   return true;
  }

  if(type==='call-resume'){
   if(!call.acceptedPeerId||![call.callerUserId,call.targetId].includes(meta.userId))return true;
   const blocked=await this.withIdentity(async client=>{
    const rows=(await client.query('SELECT 1 FROM kinnect_core.blocks WHERE (actor=$1 AND target=$2) OR (actor=$2 AND target=$1) LIMIT 1',[call.callerUserId,call.targetId])).rows;
    return rows.length>0;
   });
   if(blocked){await this.finishCall(call,'unavailable');return true;}
   const isCaller=meta.userId===call.callerUserId;
   const prevPeer=isCaller?call.callerPeerId:call.acceptedPeerId;
   const hadReconnect=Boolean(call.reconnectDeadlines?.[meta.userId]);
   if(!hadReconnect&&prevPeer===meta.peerId)return true;
   if(hadReconnect)delete call.reconnectDeadlines[meta.userId];
   if(isCaller)call.callerPeerId=meta.peerId;
   else{call.acceptedPeerId=meta.peerId;call.targetPeerIds=[meta.peerId];}
   await this.persistAndSchedule();
   if(!Object.keys(call.reconnectDeadlines||{}).length){
    for(const pid of [call.callerPeerId,call.acceptedPeerId]){
     const endpoint=this.socketByPeer(pid);
     if(endpoint)sendJson(endpoint,{type:'call-resumed',callId:call.id});
    }
   }
   return true;
  }

  const isCallerPeer=call.callerPeerId===meta.peerId;
  const isTargetPeer=call.targetPeerIds.includes(meta.peerId)||call.acceptedPeerId===meta.peerId;
  if(!isCallerPeer&&!isTargetPeer)return true;

  if(type==='call-end'){
   await this.finishCall(call,'ended');
   return true;
  }

  if(type==='call-accept'&&isTargetPeer&&!call.acceptedPeerId){
   const busyElsewhere=this.inGroupCall(meta.userId)||[...this.calls.values()].some(o=>o.id!==call.id&&(o.callerUserId===meta.userId||o.targetId===meta.userId));
   if(busyElsewhere){await this.finishCall(call,'busy');return true;}
   call.acceptedPeerId=meta.peerId;
   call.acceptedAt=Date.now();
   call.ringDeadline=null;
   const wasPushed=Boolean(call.pushed);
   call.pushed=false;
   for(const otherPid of call.targetPeerIds){
    if(otherPid===meta.peerId)continue;
    const otherWs=this.socketByPeer(otherPid);
    if(otherWs)sendJson(otherWs,{type:'call-ended',callId:call.id,reason:'answered_elsewhere'});
   }
   call.targetPeerIds=[meta.peerId];
   await this.persistAndSchedule();
   if(wasPushed){
    const tokens=await this.getTargetFcmTokens(call.targetId);
    await sendFcmCallEnded({env:this.env,targetId:call.targetId,call,reason:'answered',callerInfo:call.callerInfo,tokens}).catch(()=>{});
   }
   const callerWs=this.socketByPeer(call.callerPeerId);
   if(callerWs)sendJson(callerWs,{type:'call-accepted',callId:call.id});
   sendJson(ws,{type:'call-accepted',callId:call.id});
   return true;
  }

  if(type==='call-signal'&&call.acceptedPeerId){
   const targetPid=isCallerPeer?call.acceptedPeerId:call.callerPeerId;
   const targetWs=this.socketByPeer(targetPid);
   if(!targetWs){
    if(!call.reconnectDeadlines?.[isCallerPeer?call.targetId:call.callerUserId])await this.finishCall(call,'unavailable');
    return true;
   }
   const desc=m.description||m.signal?.description;
   const cand=m.candidate||m.signal?.candidate;
   if(desc&&['offer','answer'].includes(desc.type)&&typeof desc.sdp==='string'&&desc.sdp.length<100000){
    sendJson(targetWs,{type:'call-signal',callId:call.id,description:desc,signal:{description:desc}});
   }else if(cand&&typeof cand==='object'){
    sendJson(targetWs,{type:'call-signal',callId:call.id,candidate:cand,signal:{candidate:cand}});
   }
   return true;
  }

  return true;
 }

 async handleGroupCallMessage(ws,meta,m){
  const type=String(m.type||'');
  if(!type.startsWith('group-call-'))return false;
  const sendErr=message=>sendJson(ws,{type:'group-call-error',groupId:m.groupId||meta.groupCallId||'',message});

  if(type==='group-call-join'){
   const groupId=typeof m.groupId==='string'?m.groupId.trim():'';
   if(!groupId){sendErr('Bạn không phải thành viên nhóm này.');return true;}
   if(this.inDirectCall(meta.userId)){sendErr('Bạn đang trong một cuộc gọi khác.');return true;}

   const groupCheck=await this.withChatDb(async db=>{
    const conv=await db.prepare(SQL.conversationKind).bind(groupId).first();
    if(!conv||conv.kind!=='group')return null;
    const isMember=await db.prepare(SQL.memberCheck).bind(groupId,meta.userId).first();
    if(!isMember)return null;
    const allMembers=(await db.prepare(SQL.members).bind(groupId).all()).results.map(r=>r.user_id);
    return {memberIds:allMembers};
   });
   if(!groupCheck){sendErr('Bạn không phải thành viên nhóm này.');return true;}

   if(meta.groupCallId&&meta.groupCallId!==groupId)await this.leaveGroupCall(ws);

   let room=this.groupRooms.get(groupId);
   const isNewRoom=!room;
   const mode=m.mode==='video'?'video':'audio';
   if(!room){
    room={groupId,mode,startedAt:Date.now(),members:new Map(),memberUserIds:groupCheck.memberIds,blockedUserPairs:new Set()};
    this.groupRooms.set(groupId,room);
   }else{
    room.memberUserIds=groupCheck.memberIds;
    if(mode==='video'&&room.mode!=='video')room.mode='video';
   }

   // Refresh block relationships among participants in this room.
   const involvedUsers=[...new Set([meta.userId,...[...room.members.values()].map(e=>e.userId)])];
   const blockedPairs=await this.withIdentity(async client=>{
    const rows=(await client.query('SELECT actor,target FROM kinnect_core.blocks WHERE actor=ANY($1::text[]) AND target=ANY($1::text[])',[involvedUsers])).rows;
    return rows.map(r=>blockPairKey(r.actor,r.target));
   });
   room.blockedUserPairs=new Set(blockedPairs||[]);

   // Replace previous socket of same user in same group call.
   for(const [oldPeerId,entry] of [...room.members.entries()]){
    if(entry.userId===meta.userId&&oldPeerId!==meta.peerId){
     room.members.delete(oldPeerId);
     const oldWs=this.socketByPeer(oldPeerId);
     if(oldWs){
      this.setMeta(oldWs,{groupCallId:null});
      sendJson(oldWs,{type:'group-call-ended',groupId,reason:'joined_elsewhere'});
     }
     for(const other of room.members.values()){
      if(room.blockedUserPairs.has(blockPairKey(meta.userId,other.userId)))continue;
      const otherWs=this.socketByPeer(other.peerId);
      if(otherWs)sendJson(otherWs,{type:'group-call-peer-left',groupId,peerId:oldPeerId,userId:meta.userId});
     }
    }
   }

   if(!room.members.has(meta.peerId)&&room.members.size>=MAX_GROUP_CALL_PARTICIPANTS){
    sendErr(`Cuộc gọi nhóm đã đạt tối đa ${MAX_GROUP_CALL_PARTICIPANTS} người tham gia.`);
    return true;
   }

   const existingPeerIds=[...room.members.entries()]
    .filter(([pid,entry])=>pid!==meta.peerId&&!room.blockedUserPairs.has(blockPairKey(meta.userId,entry.userId)))
    .map(([pid])=>pid);

   room.members.set(meta.peerId,{
    peerId:meta.peerId,
    userId:meta.userId,
    name:meta.name||'Kinnect',
    username:meta.username||'',
    avatar:meta.avatar||null,
    muted:false,
    video:mode==='video'
   });
   this.setMeta(ws,{groupCallId:groupId});
   await this.persistAndSchedule();

   const state=this.serializeGroupState(room,meta.userId);
   sendJson(ws,{type:'group-call-joined',groupId,mode:room.mode,selfId:meta.peerId,peers:existingPeerIds,participants:state.participants});

   for(const entry of room.members.values()){
    if(entry.peerId===meta.peerId)continue;
    if(room.blockedUserPairs.has(blockPairKey(meta.userId,entry.userId)))continue;
    const peerWs=this.socketByPeer(entry.peerId);
    if(peerWs)sendJson(peerWs,{type:'group-call-peer-joined',groupId,peerId:meta.peerId,userId:meta.userId,name:meta.name||'Kinnect',video:mode==='video'});
   }
   this.broadcastGroupState(groupId,room.memberUserIds);
   if(isNewRoom&&isFcmConfigured(this.env)){
    const otherMembers=room.memberUserIds.filter(uid=>uid&&uid!==meta.userId&&!room.blockedUserPairs.has(blockPairKey(meta.userId,uid)));
    for(const memberId of otherMembers){
     if(this.socketsByUser(memberId).some(s=>this.getMeta(s).visible))continue;
     const tokens=await this.getTargetFcmTokens(memberId);
     if(tokens.length){
      await sendFcmSocialNotification({
       env:this.env,
       userId:memberId,
       actor:{id:meta.userId,name:meta.name||'Kinnect'},
       kind:'group_call',
       ref:groupId,
       notificationId:`gcall_${groupId}_${Date.now()}`,
       tokens
      }).catch(()=>{});
     }
    }
   }
   return true;
  }

  if(type==='group-call-leave'){
   await this.leaveGroupCall(ws);
   return true;
  }

  if(type==='group-call-media'){
   const groupId=meta.groupCallId;
   const room=groupId&&this.groupRooms.get(groupId);
   const entry=room?.members.get(meta.peerId);
   if(!entry)return true;
   if(typeof m.muted==='boolean')entry.muted=m.muted;
   if(typeof m.video==='boolean')entry.video=m.video;
   await this.persistAndSchedule();
   this.broadcastGroupState(groupId,room.memberUserIds);
   return true;
  }

  if(type==='group-call-signal'){
   const groupId=meta.groupCallId;
   const room=groupId&&this.groupRooms.get(groupId);
   if(!room||!room.members.has(meta.peerId))return true;
   const targetEntry=room.members.get(m.to);
   if(!targetEntry||targetEntry.peerId===meta.peerId)return true;
   if(room.blockedUserPairs.has(blockPairKey(meta.userId,targetEntry.userId)))return true;
   const targetWs=this.socketByPeer(targetEntry.peerId);
   if(!targetWs)return true;
   const desc=m.description||m.signal?.description;
   const cand=m.candidate||m.signal?.candidate;
   if(desc&&['offer','answer'].includes(desc.type)&&typeof desc.sdp==='string'&&desc.sdp.length<100000){
    sendJson(targetWs,{type:'group-call-signal',groupId,from:meta.peerId,fromUserId:meta.userId,description:desc});
   }else if(cand&&typeof cand==='object'){
    sendJson(targetWs,{type:'group-call-signal',groupId,from:meta.peerId,fromUserId:meta.userId,candidate:cand});
   }
   return true;
  }

  return true;
 }

 async handleTypingMessage(ws,meta,m){
  if(m.type!=='chat-typing')return false;
  const {kind,targetId,typing}=m;
  if(!['direct','group'].includes(kind)||typeof targetId!=='string'||!targetId||targetId.length>80||typeof typing!=='boolean')return true;
  const prev=this.typingAt.get(meta.peerId);
  const now=Date.now();
  if(typing&&prev&&prev.kind===kind&&prev.targetId===targetId&&now-prev.sentAt<700)return true;
  this.typingAt.set(meta.peerId,typing?{kind,targetId,sentAt:now}:null);

  let recipients=[];
  if(kind==='direct'){
   if(targetId===meta.userId)return true;
   const allowed=await this.withIdentity(async client=>{
    const rows=(await client.query('SELECT id,suspended,profile FROM kinnect_core.users WHERE id=$1',[targetId])).rows;
    const target=rows[0];
    if(!target||target.suspended!==0)return false;
    const blocked=(await client.query('SELECT 1 FROM kinnect_core.blocks WHERE (actor=$1 AND target=$2) OR (actor=$2 AND target=$1) LIMIT 1',[meta.userId,targetId])).rows.length>0;
    if(blocked)return false;
    const dmMode=target.profile?.dm_mode||'everyone';
    if(dmMode==='nobody')return false;
    if(dmMode==='friends'){
     const pair=[meta.userId,targetId].sort();
     const friends=(await client.query("SELECT 1 FROM kinnect_core.friendships WHERE low_id=$1 AND high_id=$2 AND status='accepted'",pair)).rows.length>0;
     if(!friends)return false;
    }
    return true;
   });
   if(allowed!==false)recipients=[targetId];
  }else{
   const others=await this.withChatDb(async db=>{
    const isMember=await db.prepare(SQL.memberCheck).bind(targetId,meta.userId).first();
    if(!isMember)return [];
    return (await db.prepare(SQL.otherMembers).bind(targetId,meta.userId).all()).results.map(r=>r.user_id);
   });
   if(others&&others.length){
    const filtered=await this.withIdentity(async client=>{
     const rows=(await client.query(
      `SELECT u.id FROM kinnect_core.users u
       WHERE u.id=ANY($1::text[]) AND u.suspended=0
       AND NOT EXISTS(SELECT 1 FROM kinnect_core.blocks b WHERE (b.actor=$2 AND b.target=u.id) OR (b.actor=u.id AND b.target=$2))`,
      [others,meta.userId]
     )).rows;
     return rows.map(r=>r.id);
    });
    recipients=filtered||others;
   }
  }

  const conversationId=kind==='direct'?meta.userId:targetId;
  this.pushToUsers(recipients,{type:'chat-typing',kind,conversationId,userId:meta.userId,name:meta.name||'Kinnect',typing});
  return true;
 }

 async handleDisconnect(ws){
  await this.ensureLoaded();
  const meta=this.getMeta(ws);
  if(!meta.peerId)return;
  this.typingAt.delete(meta.peerId);
  this.leaveLiveRoom(ws);
  await this.leaveGroupCall(ws);
  const now=Date.now();
  let changed=false;
  for(const call of [...this.calls.values()]){
   if(call.callerPeerId===meta.peerId||call.acceptedPeerId===meta.peerId){
    if(!call.acceptedPeerId){
     await this.finishCall(call,'disconnected');
     continue;
    }
    call.reconnectDeadlines=call.reconnectDeadlines||{};
    if(!call.reconnectDeadlines[meta.userId]){
     call.reconnectDeadlines[meta.userId]=now+RECONNECT_GRACE_MS;
     changed=true;
     const otherPid=call.callerPeerId===meta.peerId?call.acceptedPeerId:call.callerPeerId;
     const otherWs=this.socketByPeer(otherPid);
     if(otherWs)sendJson(otherWs,{type:'call-reconnecting',callId:call.id});
    }
   }else if(call.targetPeerIds.includes(meta.peerId)){
    call.targetPeerIds=call.targetPeerIds.filter(pid=>pid!==meta.peerId);
    changed=true;
    if(!call.targetPeerIds.length&&!call.acceptedPeerId){
     await this.recordCallEvent(call.callerUserId,call.targetId,call.mode,'missed');
     await this.finishCall(call,'unavailable');
    }
   }
  }
  if(changed)await this.persistAndSchedule();
 }

 async enforceBlock(actorId,targetId){
  await this.ensureLoaded();
  for(const call of [...this.calls.values()]){
   if((call.callerUserId===actorId&&call.targetId===targetId)||(call.callerUserId===targetId&&call.targetId===actorId)){
    await this.finishCall(call,'unavailable');
   }
  }
  const key=blockPairKey(actorId,targetId);
  let changed=false;
  for(const room of this.groupRooms.values()){
   const participants=[...room.members.values()];
   const a=participants.find(p=>p.userId===actorId);
   const b=participants.find(p=>p.userId===targetId);
   if(a&&b){
    room.blockedUserPairs.add(key);
    changed=true;
    const wsA=this.socketByPeer(a.peerId),wsB=this.socketByPeer(b.peerId);
    if(wsA)sendJson(wsA,{type:'group-call-peer-left',groupId:room.groupId,peerId:b.peerId,userId:b.userId});
    if(wsB)sendJson(wsB,{type:'group-call-peer-left',groupId:room.groupId,peerId:a.peerId,userId:a.userId});
    this.broadcastGroupState(room.groupId,room.memberUserIds);
   }
  }
  if(changed)await this.persistAndSchedule();
 }

 async fetch(request){
  await this.ensureLoaded();
  const url=new URL(request.url);
  const path=url.pathname;

  if(request.headers.get('Upgrade')?.toLowerCase()==='websocket'){
   const userId=request.headers.get('X-User-Id')||'';
   const tokenHash=request.headers.get('X-Session-Hash')||'';
   const expires=Number(request.headers.get('X-Session-Expires')||0);
   if(!userId||!tokenHash||!Number.isFinite(expires)||expires<=Date.now()){
    return new Response('Unauthorized',{status:401});
   }
   const name=decodeURIComponent(request.headers.get('X-User-Name')||'Kinnect');
   const username=decodeURIComponent(request.headers.get('X-User-Username')||'');
   const avatar=request.headers.get('X-User-Avatar')||null;
   const peerId=randomUUID();
   const pair=new WebSocketPair(),[client,server]=Object.values(pair);
   this.ctx.acceptWebSocket(server,[userId,peerId]);
   const meta={peerId,userId,name,username,avatar,tokenHash,expires,visible:false,groupCallId:null,liveRoomId:null};
   server.serializeAttachment(meta);
   sendJson(server,{type:'welcome',id:peerId,callResume:true,push:false});
   sendJson(server,{type:'rooms',rooms:this.listLiveRooms(userId)});

   // If this user has an active ringing incoming call, ring the newly connected socket immediately.
   let joinedRing=false;
   for(const call of this.calls.values()){
    if(call.targetId===userId&&!call.acceptedPeerId&&!call.targetPeerIds.includes(peerId)){
     call.targetPeerIds.push(peerId);
     joinedRing=true;
     sendJson(server,{type:'call-incoming',callId:call.id,mode:call.mode,from:call.callerInfo});
    }
   }
   if(joinedRing)await this.persistAndSchedule();
   else if(this.ctx.storage&&typeof this.ctx.storage.setAlarm==='function'){
    await this.ctx.storage.setAlarm(Date.now()+SESSION_SWEEP_MS);
   }
   return new Response(null,{status:101,webSocket:client});
  }

  if(path==='/group-state'&&request.method==='GET'){
   const groupId=url.searchParams.get('groupId')||'';
   const viewerId=url.searchParams.get('viewerId')||null;
   const room=this.groupRooms.get(groupId);
   return Response.json(room?this.serializeGroupState(room,viewerId):{active:false,groupId,mode:'audio',startedAt:null,participants:[]});
  }

  if(path==='/live-rooms'&&request.method==='GET'){
   const viewerId=url.searchParams.get('viewerId')||null;
   return Response.json({rooms:this.listLiveRooms(viewerId)});
  }

  if(path==='/notify'&&request.method==='POST'){
   const body=await request.json().catch(()=>({}));
   this.pushToUsers(body.userIds||[],body.events||['conversations-changed']);
   return Response.json({ok:true});
  }

  if(path==='/push-device/upsert'&&request.method==='POST'){
   const {userId,kind,token,updated=Date.now()}=await request.json().catch(()=>({}));
   if(userId&&kind&&token){
    this.pushDevices.set(`${kind}:${token}`,{userId,kind,token,updated});
    if(this.ctx.storage)await this.ctx.storage.put('pushDevices',[...this.pushDevices.values()]);
   }
   return Response.json({ok:true});
  }

  if((path==='/push-device/delete'||path==='/push-device/prune')&&request.method==='POST'){
   const {userId,kind,token}=await request.json().catch(()=>({}));
   if(kind&&token){
    const cur=this.pushDevices.get(`${kind}:${token}`);
    if(cur&&(!userId||cur.userId===userId)){
     this.pushDevices.delete(`${kind}:${token}`);
     if(this.ctx.storage)await this.ctx.storage.put('pushDevices',[...this.pushDevices.values()]);
    }
   }
   return Response.json({ok:true});
  }

  if(path==='/push-device/list'&&request.method==='POST'){
   const {userId,kind='fcm'}=await request.json().catch(()=>({}));
   const tokens=[];
   for(const entry of this.pushDevices.values()){
    if(entry.userId===userId&&entry.kind===kind)tokens.push(entry.token);
   }
   return Response.json({tokens});
  }

  if(path==='/decline'&&request.method==='POST'){
   const {userId,callId}=await request.json().catch(()=>({}));
   const call=this.calls.get(callId);
   if(call&&call.targetId===userId&&!call.acceptedPeerId){
    await this.recordCallEvent(call.callerUserId,call.targetId,call.mode,'declined');
    await this.finishCall(call,'declined');
   }
   return Response.json({ok:true});
  }

  if(path==='/block'&&request.method==='POST'){
   const {actorId,targetId}=await request.json().catch(()=>({}));
   if(actorId&&targetId)await this.enforceBlock(actorId,targetId);
   return Response.json({ok:true});
  }

  if(path==='/revoke'&&request.method==='POST'){
   const {tokenHash}=await request.json().catch(()=>({}));
   for(const ws of this.allSockets()){
    if(this.getMeta(ws).tokenHash===tokenHash){
     await this.handleDisconnect(ws);
     try{ws.close(4401,'Session ended');}catch{}
    }
   }
   return Response.json({ok:true});
  }

  if(path==='/oauth-state/put'&&request.method==='POST'){
   const {key,value,ttlMs=60000}=await request.json().catch(()=>({}));
   if(typeof key!=='string'||!key||!value||!this.ctx.storage)return Response.json({ok:false},{status:400});
   await this.ctx.storage.put('oauth:'+key,{...value,expires:Date.now()+Math.min(Math.max(Number(ttlMs)||60000,1000),900000)});
   return Response.json({ok:true});
  }

  if(path==='/oauth-state/get'&&request.method==='POST'){
   const {key,consume=false}=await request.json().catch(()=>({}));
   if(typeof key!=='string'||!key||!this.ctx.storage)return Response.json({value:null});
   const stored=await this.ctx.storage.get('oauth:'+key);
   if(!stored||stored.expires<Date.now()){
    if(stored)await this.ctx.storage.delete('oauth:'+key).catch(()=>{});
    return Response.json({value:null});
   }
   if(consume)await this.ctx.storage.delete('oauth:'+key).catch(()=>{});
   return Response.json({value:stored});
  }

  if(path==='/oauth-state/delete'&&request.method==='POST'){
   const {key}=await request.json().catch(()=>({}));
   if(typeof key==='string'&&key&&this.ctx.storage)await this.ctx.storage.delete('oauth:'+key).catch(()=>{});
   return Response.json({ok:true});
  }

  return new Response('Not found',{status:404});
 }

 async webSocketMessage(ws,message){
  await this.ensureLoaded();
  if(typeof message!=='string')return;
  if(message==='ping'){try{ws.send('pong');}catch{}return;}
  if(message.length>MAX_WS_MESSAGE_BYTES)return;
  const meta=this.getMeta(ws);
  if(!meta.userId||(meta.expires&&meta.expires<=Date.now())){
   await this.handleDisconnect(ws);
   try{ws.close(4401,'Session ended');}catch{}
   return;
  }
  let m;
  try{m=JSON.parse(message);}catch{return;}
  if(!m||typeof m!=='object'||Array.isArray(m))return;
  if(m.type==='ping'){sendJson(ws,{type:'pong'});return;}
  if(m.type==='visibility'){this.setMeta(ws,{visible:!!m.visible});return;}
  if(await this.handleCallMessage(ws,meta,m))return;
  if(await this.handleGroupCallMessage(ws,meta,m))return;
  if(await this.handleLiveMessage(ws,meta,m))return;
  if(await this.handleTypingMessage(ws,meta,m))return;
 }

 async webSocketClose(ws){
  await this.handleDisconnect(ws);
 }

 async webSocketError(ws){
  await this.handleDisconnect(ws);
 }

 async alarm(){
  await this.ensureLoaded();
  const now=Date.now();
  for(const ws of this.allSockets()){
   const meta=this.getMeta(ws);
   if(meta.expires&&meta.expires<=now){
    await this.handleDisconnect(ws);
    try{ws.close(4401,'Session ended');}catch{}
   }
  }
  for(const call of [...this.calls.values()]){
   if(!call.acceptedPeerId&&call.ringDeadline&&call.ringDeadline<=now){
    await this.recordCallEvent(call.callerUserId,call.targetId,call.mode,'missed');
    await this.finishCall(call,'missed');
    continue;
   }
   const expiredReconnect=Object.values(call.reconnectDeadlines||{}).some(deadline=>deadline<=now);
   if(expiredReconnect){
    await this.finishCall(call,'disconnected');
   }
  }
  await this.persistAndSchedule();
 }
}

export async function notifyCallHub(env,userIds,events=['conversations-changed']){
 if(!env.CALL_HUB||!userIds?.length)return;
 try{
  const stub=env.CALL_HUB.get(env.CALL_HUB.idFromName('global-v1'));
  await stub.fetch('https://call-hub/notify',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({userIds:[...new Set(userIds)],events})});
 }catch{}
}

export async function notifyCallHubBlock(env,actorId,targetId){
 if(!env.CALL_HUB||!actorId||!targetId)return;
 try{
  const stub=env.CALL_HUB.get(env.CALL_HUB.idFromName('global-v1'));
  await stub.fetch('https://call-hub/block',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({actorId,targetId})});
 }catch{}
}

export async function revokeCallHubSession(env,tokenHash){
 if(!env.CALL_HUB||!tokenHash)return;
 try{
  const stub=env.CALL_HUB.get(env.CALL_HUB.idFromName('global-v1'));
  await stub.fetch('https://call-hub/revoke',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({tokenHash})});
 }catch{}
}
