import {randomUUID} from 'node:crypto';
import {profile} from './profile.js';
import {notifyCallHubBlock} from './call-hub.js';
import {sendFcmSocialNotification} from './firebase-push.js';
export async function basicDirectory({request,env,client,user,json,runBackground}){
 const schedulePush=p=>typeof runBackground==='function'?runBackground(p):Promise.resolve(p).catch(()=>{});
 const url=new URL(request.url),path=url.pathname,match=path.match(/^\/api\/users\/([A-Za-z0-9_-]+)(?:\/(block|stats|followers|following|follow|friend-request|friend-request\/respond|friendship))?$/);
 if(!['/api/discover','/api/friends','/api/friend-requests','/api/friend-suggestions','/api/blocks'].includes(path)&&!match)return null;
 if(match?.[2]==='block'){
  if(match[1]===user.id)return json({error:'Không thể chặn tài khoản của bạn.'},400);
  if(request.method==='POST'){
   const [low,high]=[user.id,match[1]].sort();
   await client.query('BEGIN');
   try{
    await client.query('INSERT INTO kinnect_core.blocks(actor,target) SELECT $1,id FROM kinnect_core.users WHERE id=$2 ON CONFLICT DO NOTHING',[user.id,match[1]]);
    await client.query('DELETE FROM kinnect_core.follows WHERE (actor=$1 AND target=$2) OR (actor=$2 AND target=$1)',[user.id,match[1]]);
    await client.query('DELETE FROM kinnect_core.friendships WHERE low_id=$1 AND high_id=$2',[low,high]);
    await client.query('COMMIT');
    await notifyCallHubBlock(env,user.id,match[1]);
   }catch(err){await client.query('ROLLBACK');throw err;}
  }
  else if(request.method==='DELETE')await client.query('DELETE FROM kinnect_core.blocks WHERE actor=$1 AND target=$2',[user.id,match[1]]);
  else return json({error:'Phương thức không hỗ trợ.'},405);
  return json({ok:true});
 }
 if(match?.[2]==='follow'){
  const targetId=match[1];
  if(targetId===user.id)return json({error:'Không thể tự theo dõi.'},400);
  const blocked=(await client.query('SELECT 1 FROM kinnect_core.blocks WHERE (actor=$1 AND target=$2) OR (actor=$2 AND target=$1) LIMIT 1',[user.id,targetId])).rows.length>0;
  if(blocked)return json({error:'Không tìm thấy người dùng.'},404);
  if(request.method==='POST'){
   const now=Date.now(),notifId='follow_'+randomUUID().replace(/-/g,'').slice(0,20);
   await client.query('INSERT INTO kinnect_core.follows(actor,target) SELECT $1,id FROM kinnect_core.users WHERE id=$2 AND suspended=0 ON CONFLICT DO NOTHING',[user.id,targetId]);
   await client.query("INSERT INTO kinnect_core.notifications(id,user_id,actor,kind,ref,seen,created) VALUES($1,$2,$3,'follow',$3,0,$4) ON CONFLICT(id) DO NOTHING",[notifId,targetId,user.id,now]);
   await schedulePush(sendFcmSocialNotification({env,client,userId:targetId,actor:user,kind:'follow',ref:user.id,notificationId:notifId,created:now}));
   return json({ok:true,following:true});
  }
  if(request.method==='DELETE'){
   await client.query('DELETE FROM kinnect_core.follows WHERE actor=$1 AND target=$2',[user.id,targetId]);
   return json({ok:true,following:false});
  }
  return json({error:'Phương thức không hỗ trợ.'},405);
 }
 if(match?.[2]==='friend-request'||match?.[2]==='friend-request/respond'||match?.[2]==='friendship'){
  const targetId=match[1];
  if(targetId===user.id)return json({error:'Thao tác không hợp lệ.'},400);
  const blocked=(await client.query('SELECT 1 FROM kinnect_core.blocks WHERE (actor=$1 AND target=$2) OR (actor=$2 AND target=$1) LIMIT 1',[user.id,targetId])).rows.length>0;
  if(blocked)return json({error:'Không tìm thấy người dùng.'},404);
  const [low,high]=[user.id,targetId].sort();
  if(match[2]==='friend-request'&&request.method==='POST'){
   const targetExists=(await client.query('SELECT id FROM kinnect_core.users WHERE id=$1 AND suspended=0',[targetId])).rows[0];
   if(!targetExists)return json({error:'Không tìm thấy người dùng.'},404);
   const cur=(await client.query('SELECT * FROM kinnect_core.friendships WHERE low_id=$1 AND high_id=$2',[low,high])).rows[0];
   if(cur?.status==='accepted')return json({ok:true,friendship:'friends'});
   if(cur?.status==='pending'&&cur.requester!==user.id){
    const now=Date.now(),notifId='fa_'+randomUUID().replace(/-/g,'').slice(0,20);
    await client.query("UPDATE kinnect_core.friendships SET status='accepted' WHERE low_id=$1 AND high_id=$2",[low,high]);
    await client.query("INSERT INTO kinnect_core.notifications(id,user_id,actor,kind,ref,seen,created) VALUES($1,$2,$3,'friend_accept',$3,0,$4) ON CONFLICT(id) DO NOTHING",[notifId,targetId,user.id,now]);
    await schedulePush(sendFcmSocialNotification({env,client,userId:targetId,actor:user,kind:'friend_accept',ref:user.id,notificationId:notifId,created:now}));
    return json({ok:true,friendship:'friends'});
   }
   const now=Date.now(),notifId='fr_'+randomUUID().replace(/-/g,'').slice(0,20);
   if(!cur)await client.query("INSERT INTO kinnect_core.friendships(low_id,high_id,status,requester,created) VALUES($1,$2,'pending',$3,$4) ON CONFLICT DO NOTHING",[low,high,user.id,now]);
   await client.query("INSERT INTO kinnect_core.notifications(id,user_id,actor,kind,ref,seen,created) VALUES($1,$2,$3,'friend_request',$3,0,$4) ON CONFLICT(id) DO NOTHING",[notifId,targetId,user.id,now]);
   await schedulePush(sendFcmSocialNotification({env,client,userId:targetId,actor:user,kind:'friend_request',ref:user.id,notificationId:notifId,created:now}));
   return json({ok:true,friendship:'outgoing'});
  }
  if(match[2]==='friend-request'&&request.method==='DELETE'){
   await client.query("DELETE FROM kinnect_core.friendships WHERE low_id=$1 AND high_id=$2 AND status='pending' AND requester=$3",[low,high,user.id]);
   return json({ok:true,friendship:'none'});
  }
  if(match[2]==='friend-request/respond'&&request.method==='POST'){
   let b={};try{b=JSON.parse((await request.text())||'{}');}catch{}
   const action=b?.action==='accept'?'accept':'decline';
   if(action==='accept'){
    const now=Date.now(),notifId='fa_'+randomUUID().replace(/-/g,'').slice(0,20);
    const upd=await client.query("UPDATE kinnect_core.friendships SET status='accepted' WHERE low_id=$1 AND high_id=$2 AND status='pending' AND requester<>$3 RETURNING *",[low,high,user.id]);
    if(upd.rows.length){
     await client.query("INSERT INTO kinnect_core.notifications(id,user_id,actor,kind,ref,seen,created) VALUES($1,$2,$3,'friend_accept',$3,0,$4) ON CONFLICT(id) DO NOTHING",[notifId,targetId,user.id,now]);
     await schedulePush(sendFcmSocialNotification({env,client,userId:targetId,actor:user,kind:'friend_accept',ref:user.id,notificationId:notifId,created:now}));
    }
    return json({ok:true,friendship:upd.rows.length?'friends':'none'});
   }
   await client.query("DELETE FROM kinnect_core.friendships WHERE low_id=$1 AND high_id=$2 AND status='pending'",[low,high]);
   return json({ok:true,friendship:'none'});
  }
  if(match[2]==='friendship'&&request.method==='DELETE'){
   await client.query("DELETE FROM kinnect_core.friendships WHERE low_id=$1 AND high_id=$2 AND status='accepted'",[low,high]);
   return json({ok:true,friendship:'none'});
  }
  return json({error:'Phương thức không hỗ trợ.'},405);
 }
 if(request.method!=='GET')return json({error:'Chức năng này cần máy chủ PC.'},503);
 if(path==='/api/blocks'){
  const blockedRows=(await client.query('SELECT u.* FROM kinnect_core.blocks b JOIN kinnect_core.users u ON u.id=b.target WHERE b.actor=$1 ORDER BY u.created DESC',[user.id])).rows;
  return json({users:blockedRows.map(r=>profile(r,false))});
 }
 const excluded=(await client.query('SELECT target id FROM kinnect_core.blocks WHERE actor=$1 UNION SELECT actor id FROM kinnect_core.blocks WHERE target=$1',[user.id])).rows.map(x=>x.id);
 const friends=(await client.query('SELECT * FROM kinnect_core.friendships WHERE low_id=$1 OR high_id=$1',[user.id])).rows;
 const following=(await client.query('SELECT target FROM kinnect_core.follows WHERE actor=$1',[user.id])).rows.map(x=>x.target);
 const render=row=>{const peer=friends.find(f=>[f.low_id,f.high_id].includes(row.id));return {...profile(row,row.id===user.id),...(row._distanceKm!==undefined?{distanceKm:row._distanceKm}:{}),following:following.includes(row.id),friendship:peer?(peer.status==='accepted'?'friends':peer.requester===user.id?'outgoing':'incoming'):'none',posts:0,followers:0,followingCount:0};};
 if(match){
  if(excluded.includes(match[1]))return json({error:'Không tìm thấy người dùng.'},404);
  if(match[2]==='stats'){
   const target=(await client.query('SELECT id FROM kinnect_core.users WHERE id=$1 AND suspended=0',[match[1]])).rows[0];
   if(!target)return json({error:'Không tìm thấy người dùng.'},404);
   const postsCount=(await client.query('SELECT COUNT(*)::int AS c FROM kinnect_core.feed_snapshot WHERE author_id=$1 AND hidden=0',[match[1]])).rows[0]?.c||0;
   const followersCount=(await client.query('SELECT COUNT(*)::int AS c FROM kinnect_core.follows WHERE target=$1',[match[1]])).rows[0]?.c||0;
   const followingCount=(await client.query('SELECT COUNT(*)::int AS c FROM kinnect_core.follows WHERE actor=$1',[match[1]])).rows[0]?.c||0;
   return json({posts:postsCount,followers:followersCount,following:followingCount});
  }
  if(match[2]==='followers'||match[2]==='following'){
   const joinCol=match[2]==='followers'?'f.actor':'f.target';
   const whereCol=match[2]==='followers'?'f.target':'f.actor';
   const list=(await client.query(`SELECT u.* FROM kinnect_core.follows f JOIN kinnect_core.users u ON u.id=${joinCol} WHERE ${whereCol}=$1 AND u.suspended=0 AND NOT(u.id=ANY($2::text[])) ORDER BY u.created DESC LIMIT 200`,[match[1],excluded])).rows;
   return json({users:list.map(render)});
  }
  const person=(await client.query('SELECT * FROM kinnect_core.users WHERE id=$1 AND suspended=0',[match[1]])).rows[0];
  return person?json({user:render(person)}):json({error:'Không tìm thấy người dùng.'},404);
 }
 const q=(url.searchParams.get('q')||'').trim().replace(/^@+/,'').toLowerCase();
 if(path==='/api/friend-suggestions')return json({users:[]});
 if(path==='/api/friend-requests'){
  const peerIds=[...new Set(friends.filter(f=>f.status==='pending').map(f=>f.low_id===user.id?f.high_id:f.low_id))].filter(id=>id!==user.id);
  const peerRows=peerIds.length?(await client.query('SELECT * FROM kinnect_core.users WHERE id=ANY($1::text[]) AND suspended=0 AND NOT(id=ANY($2::text[]))',[peerIds,excluded])).rows:[];
  const pending=peerRows.map(render);
  return json({incoming:pending.filter(r=>r.friendship==='incoming'),outgoing:pending.filter(r=>r.friendship==='outgoing')});
 }
 if(path==='/api/friends'){
  const kind=url.searchParams.get('kind')||'friends';
  const matching=friends.filter(f=>kind==='friends'?f.status==='accepted':f.status==='pending'&&(kind==='incoming'?f.requester!==user.id:f.requester===user.id));
  const peerIds=[...new Set(matching.map(f=>f.low_id===user.id?f.high_id:f.low_id))].filter(id=>id!==user.id);
  const peerRows=peerIds.length?(await client.query('SELECT * FROM kinnect_core.users WHERE id=ANY($1::text[]) AND suspended=0 AND NOT(id=ANY($2::text[])) ORDER BY created DESC',[peerIds,excluded])).rows:[];
  const people=peerRows.filter(r=>!q||[r.name,r.username].some(s=>String(s||'').toLowerCase().includes(q)));
  return json({users:people.map(render),filterVersion:2});
 }
 const validCoord=(val,max)=>{
  if(val===null||val===undefined||val==='')return null;
  const n=Number(val);
  return Number.isFinite(n)&&Math.abs(n)<=max?n:null;
 };
 const LOCATION_TTL_MS=24*60*60*1000;
 const isNearby=url.searchParams.get('nearby')==='1';
 let myLat=null,myLng=null;
 if(isNearby){
  const myRow=(await client.query('SELECT profile FROM kinnect_core.users WHERE id=$1',[user.id])).rows[0];
  const mp=myRow?.profile||{};
  myLat=validCoord(mp.latitude,90);
  myLng=validCoord(mp.longitude,180);
  const myLocAt=Number(mp.location_at||0);
  const myNearbyOn=mp.nearby_enabled!==undefined?Boolean(mp.nearby_enabled):Boolean(mp.show_distance);
  if(!myNearbyOn||myLat===null||myLng===null||!myLocAt||(Date.now()-myLocAt)>LOCATION_TTL_MS){
   return json({users:[],locationRequired:true,filterVersion:2});
  }
 }
 const sqlRows=isNearby
  ?"SELECT * FROM kinnect_core.users WHERE suspended=0 AND id<>$1 AND NOT(id=ANY($2::text[])) AND (profile->>'latitude') IS NOT NULL AND (profile->>'longitude') IS NOT NULL ORDER BY created DESC LIMIT 500"
  :"SELECT * FROM kinnect_core.users WHERE suspended=0 AND id<>$1 AND NOT(id=ANY($2::text[])) ORDER BY created DESC LIMIT 500";
 const rows=(await client.query(sqlRows,[user.id,excluded])).rows;
 let people=rows.filter(r=>r.id!==user.id&&(!q||[r.name,r.username].some(s=>String(s||'').toLowerCase().includes(q))));
 people=people.filter(r=>r.profile?.discoverable!==0&&r.profile?.discoverable!==false);
 if(url.searchParams.get('following')==='1')people=people.filter(r=>following.includes(r.id));
 if(url.searchParams.get('sort')==='active'){
  const nowActive=Date.now();
  people=people.filter(r=>r.profile?.show_activity&&(nowActive-Number(r.profile?.last_active||0)<90000));
 }
 if(isNearby){
  const rawRad=Number(url.searchParams.get('radius'));
  const radiusKm=Number.isFinite(rawRad)&&rawRad>0?Math.min(500,Math.max(1,rawRad)):50;
  const distKmRaw=(lat1,lng1,lat2,lng2)=>{
   const toRad=d=>d*Math.PI/180,R=6371;
   const dLat=toRad(lat2-lat1),dLng=toRad(lng2-lng1);
   const a=Math.sin(dLat/2)**2+Math.cos(toRad(lat1))*Math.cos(toRad(lat2))*Math.sin(dLng/2)**2;
   return 2*R*Math.atan2(Math.sqrt(a),Math.sqrt(1-a));
  };
  const nowTs=Date.now();
  people=people.map(r=>{
   const cp=r.profile||{};
   const candNearby=cp.nearby_enabled!==undefined?Boolean(cp.nearby_enabled):Boolean(cp.show_distance);
   if(!candNearby)return null;
   const lat=validCoord(cp.latitude,90),lng=validCoord(cp.longitude,180);
   const locAt=Number(cp.location_at||0);
   if(lat===null||lng===null||!locAt||(nowTs-locAt)>LOCATION_TTL_MS)return null;
   const rawDist=distKmRaw(myLat,myLng,lat,lng);
   if(!Number.isFinite(rawDist)||rawDist>radiusKm)return null;
   const showDist=cp.show_distance!==0&&cp.show_distance!==false;
   return {...r,_rawDist:rawDist,...(showDist?{_distanceKm:Math.round(rawDist*10)/10}:{})};
  }).filter(Boolean);
  people.sort((a,b)=>(a._rawDist-b._rawDist)||(Number(b.created)-Number(a.created)));
 }
 const ranges=[['age','age'],['Weight','weight'],['Height','height']];
 for(const[key,column]of ranges){const cap=key==='age'?'Age':key,min=Number(url.searchParams.get('min'+cap)||0),max=Number(url.searchParams.get('max'+cap)||0);if(min||max)people=people.filter(r=>{const p=render(r),v=Number(p[column]);return v>0&&(!min||v>=min)&&(!max||v<=max);});}
 for(const key of ['gender','orientation','communityRole','intent']){const val=url.searchParams.get(key);if(val)people=people.filter(r=>String(render(r)[key==='intent'?'lookingFor':key]||'')===val);}
 if(url.searchParams.get('recent')==='1')people=people.filter(r=>r.profile?.show_activity&&Date.now()-Number(r.profile?.last_active||0)<86400000);
 return json({users:people.map(render),filterVersion:2});
}
