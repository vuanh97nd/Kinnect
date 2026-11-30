import {createHash,randomUUID} from 'node:crypto';

export const MAX_ATTACHMENT_BYTES=15*1024*1024;
export const MAX_ATTACHMENT_JSON_CHARS=22*1024*1024;

export const attachmentKind=mime=>mime?.startsWith('image/')?'image':mime?.startsWith('video/')?'video':mime?.startsWith('audio/')?'audio':'file';

const fail=(status,message)=>{throw Object.assign(Error(message),{status});};

export function decodeChatAttachment(file){
 if(!file)return null;
 if(typeof file!=='object'||Array.isArray(file)||typeof file.name!=='string'||typeof file.data!=='string'){
  fail(400,'Tệp đính kèm không hợp lệ.');
 }
 const prefix=file.data.slice(0,256);
 const marker=prefix.indexOf(';base64,');
 if(!prefix.startsWith('data:')||marker<5)fail(400,'Không đọc được tệp.');
 const header=prefix.slice(5,marker);
 const declaredMime=(header.split(';')[0]||'').trim().toLowerCase();
 const base64Body=file.data.slice(marker+8).trim();
 if(!base64Body||base64Body.length>Math.ceil((MAX_ATTACHMENT_BYTES*4)/3)+16){
  fail(400,'Tệp tối đa 15 MB.');
 }
 if(!/^[A-Za-z0-9+/=\r\n]+$/.test(base64Body))fail(400,'Không đọc được tệp.');
 const bytes=Buffer.from(base64Body,'base64');
 if(!bytes.length||bytes.length>MAX_ATTACHMENT_BYTES)fail(400,'Tệp tối đa 15 MB.');

 const isMp3Frame=bytes.length>=4&&bytes[0]===255&&(bytes[1]&224)===224&&(bytes[1]&24)!==8&&(bytes[1]&6)===2&&(bytes[2]&240)!==240&&(bytes[2]&12)!==12;
 let type='application/octet-stream';
 if(bytes.length>=8&&bytes.subarray(0,8).equals(Buffer.from([137,80,78,71,13,10,26,10])))type='image/png';
 else if(bytes.length>=3&&bytes[0]===255&&bytes[1]===216&&bytes[2]===255)type='image/jpeg';
 else if(bytes.length>=6&&(bytes.toString('ascii',0,6)==='GIF87a'||bytes.toString('ascii',0,6)==='GIF89a'))type='image/gif';
 else if(bytes.length>=12&&bytes.toString('ascii',0,4)==='RIFF'&&bytes.toString('ascii',8,12)==='WEBP')type='image/webp';
 else if(bytes.length>=8&&bytes.toString('ascii',4,8)==='ftyp')type=declaredMime.startsWith('audio/')?'audio/mp4':'video/mp4';
 else if(bytes.length>=4&&bytes.subarray(0,4).equals(Buffer.from([26,69,223,163])))type=declaredMime.startsWith('audio/')?'audio/webm':'video/webm';
 else if((bytes.length>=3&&bytes.toString('ascii',0,3)==='ID3')||isMp3Frame)type='audio/mpeg';
 else if(bytes.length>=12&&bytes.toString('ascii',0,4)==='RIFF'&&bytes.toString('ascii',8,12)==='WAVE')type='audio/wav';
 else if(bytes.length>=5&&bytes.toString('ascii',0,5)==='%PDF-')type='application/pdf';

 const name=file.name.replace(/[\\/\x00-\x1f\x7f]/g,'_').slice(0,180)||'tep-dinh-kem';
 const id=randomUUID();
 const sha256=createHash('sha256').update(bytes).digest('hex');
 return {id,name,type,bytes,size:bytes.byteLength,sha256,r2Key:`chat-attachments/${id}`,storageKey:`r2:chat-attachments/${id}`};
}

export function formatAttachment(row){
 if(!row)return null;
 return {
  id:row.id,
  name:row.name,
  type:row.mime_type,
  size:Number(row.byte_size),
  url:'/api/chat-attachments/'+row.id,
  kind:attachmentKind(row.mime_type)
 };
}

function parseByteRange(header,totalSize){
 if(!header||!totalSize)return null;
 const match=String(header).trim().match(/^bytes=(\d*)-(\d*)$/);
 if(!match)return {invalid:true};
 const [,startRaw,endRaw]=match;
 if(!startRaw&&!endRaw)return {invalid:true};
 let start,end;
 if(!startRaw){
  const suffix=Number(endRaw);
  if(!Number.isSafeInteger(suffix)||suffix<=0)return {invalid:true};
  start=Math.max(0,totalSize-suffix);
  end=totalSize-1;
 }else{
  start=Number(startRaw);
  end=endRaw?Number(endRaw):totalSize-1;
  if(!Number.isSafeInteger(start)||!Number.isSafeInteger(end)||start<0||start>=totalSize||end<start)return {invalid:true};
  end=Math.min(end,totalSize-1);
 }
 return {start,end,length:end-start+1};
}

const SQL={
 lookup:`SELECT a.id,a.message_id,a.name,a.mime_type,a.byte_size,a.source_sha256,a.local_key,m.conversation_id,m.sender_id,m.recalled_at,c.kind AS conversation_kind FROM chat_attachment_refs a JOIN chat_messages m ON m.id=a.message_id JOIN chat_conversations c ON c.id=m.conversation_id WHERE a.id=?`,
 member:`SELECT user_id FROM chat_members WHERE conversation_id=? AND user_id=? AND left_at IS NULL`,
 members:`SELECT user_id FROM chat_members WHERE conversation_id=? AND left_at IS NULL`,
 hidden:`SELECT 1 AS hidden FROM chat_hidden_messages WHERE message_id=? AND user_id=?`
};

export async function serveChatAttachment({request,env,client,user,json}){
 const path=new URL(request.url).pathname;
 const match=path.match(/^\/api\/chat-attachments\/([A-Za-z0-9-]+)$/);
 if(!match)return null;
 if(!['GET','HEAD'].includes(request.method))return json({error:'Phương thức không hợp lệ.'},405);
 if(!env.MEDIA_BUCKET)return json({error:'Kho lưu trữ tệp (R2) chưa được cấu hình.'},503);

 const db=env.CHAT_DB;
 const row=await db.prepare(SQL.lookup).bind(match[1]).first();
 if(!row||row.recalled_at)return json({error:'Không tìm thấy tệp.'},404);

 const membership=await db.prepare(SQL.member).bind(row.conversation_id,user.id).first();
 if(!membership)return json({error:'Không tìm thấy tệp.'},404);

 const hidden=await db.prepare(SQL.hidden).bind(row.message_id,user.id).first();
 if(hidden)return json({error:'Không tìm thấy tệp.'},404);

 if(row.conversation_kind==='direct'){
  const memberIds=(await db.prepare(SQL.members).bind(row.conversation_id).all()).results.map(r=>r.user_id);
  const blocked=(await client.query('SELECT 1 FROM kinnect_core.blocks WHERE (actor=$1 AND target=ANY($2::text[])) OR (target=$1 AND actor=ANY($2::text[])) LIMIT 1',[user.id,memberIds])).rows.length>0;
  const suspended=(await client.query('SELECT 1 FROM kinnect_core.users WHERE id=ANY($1::text[]) AND suspended<>0 LIMIT 1',[memberIds])).rows.length>0;
  if(blocked||suspended)return json({error:'Không tìm thấy tệp.'},404);
 }else{
  const denied=(await client.query(
   `SELECT 1 FROM kinnect_core.users u WHERE u.id=$2 AND u.suspended=0
    AND NOT EXISTS(SELECT 1 FROM kinnect_core.blocks b WHERE (b.actor=$1 AND b.target=$2) OR (b.actor=$2 AND b.target=$1))`,
   [user.id,row.sender_id]
  )).rows.length===0;
  if(denied)return json({error:'Không tìm thấy tệp.'},404);
 }

 const r2Key=String(row.local_key||'').startsWith('r2:')?row.local_key.slice(3):row.local_key;
 if(!r2Key)return json({error:'Không tìm thấy tệp.'},404);

 const etag=`"${row.source_sha256||row.id}"`;
 const ifNoneMatch=request.headers.get('If-None-Match');
 const inline=row.mime_type?.startsWith('image/')||row.mime_type?.startsWith('video/')||row.mime_type?.startsWith('audio/');
 const baseHeaders={
  'Content-Type':row.mime_type||'application/octet-stream',
  'Content-Disposition':`${inline?'inline':'attachment'}; filename*=UTF-8''${encodeURIComponent(row.name||'tep-dinh-kem')}`,
  'Content-Security-Policy':"default-src 'none'; sandbox",
  'X-Content-Type-Options':'nosniff',
  'Accept-Ranges':'bytes',
  'Cache-Control':'private, max-age=120',
  'ETag':etag
 };

 if(ifNoneMatch&&ifNoneMatch.split(',').map(x=>x.trim()).includes(etag)){
  return new Response(null,{status:304,headers:baseHeaders});
 }

 const totalSize=Number(row.byte_size||0);
 if(request.method==='HEAD'){
  const head=await env.MEDIA_BUCKET.head(r2Key);
  if(!head)return json({error:'Không tìm thấy tệp.'},404);
  return new Response(null,{status:200,headers:{...baseHeaders,'Content-Length':String(head.size??totalSize)}});
 }

 const rangeHeader=request.headers.get('Range');
 if(rangeHeader){
  const parsed=parseByteRange(rangeHeader,totalSize);
  if(parsed?.invalid){
   return new Response(null,{status:416,headers:{...baseHeaders,'Content-Range':`bytes */${totalSize}`}});
  }
  if(parsed){
   const obj=await env.MEDIA_BUCKET.get(r2Key,{range:{offset:parsed.start,length:parsed.length}});
   if(!obj)return json({error:'Không tìm thấy tệp.'},404);
   return new Response(obj.body,{
    status:206,
    headers:{
     ...baseHeaders,
     'Content-Range':`bytes ${parsed.start}-${parsed.end}/${totalSize}`,
     'Content-Length':String(parsed.length)
    }
   });
  }
 }

 const obj=await env.MEDIA_BUCKET.get(r2Key);
 if(!obj)return json({error:'Không tìm thấy tệp.'},404);
 return new Response(obj.body,{
  status:200,
  headers:{...baseHeaders,'Content-Length':String(obj.size??totalSize)}
 });
}
