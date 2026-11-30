import {createConsoleWalletTools} from '../lib/console-wallet-tools.js';
import {DurableObject} from 'cloudflare:workers';
import pg from '../cloud-api/node_modules/pg/lib/index.js';
import {createHmac,randomUUID,scryptSync,timingSafeEqual} from 'node:crypto';
import {durableSqlite} from './sqlite-adapter.js';
import {runConsole} from './http-adapter.js';
import {ALL_TABLES,REPLICA_TABLES,importRows,tableKeys} from './schema.js';
import {cloudSocial} from './social-facade.js';
import {createAdminConsole} from '../lib/admin-console.js';
import {createAdminAuthority} from '../lib/admin-authority.js';
import {feedSnapshot,videoSnapshot} from '../lib/feed-snapshot.js';
const HOSTS=new Set(['admin.kinnect.io.vn','hotro.kinnect.io.vn','kythuat.kinnect.io.vn','taichinh.kinnect.io.vn']);
const json=(data,status=200)=>Response.json(data,{status,headers:{'Cache-Control':'no-store','X-Kinnect-Admin-Hosting':'cloud','X-Content-Type-Options':'nosniff'}});
async function authorized(request,secret){if(!secret||secret.length<32)return false;const encode=async s=>new Uint8Array(await crypto.subtle.digest('SHA-256',new TextEncoder().encode(s)));const a=await encode(request.headers.get('Authorization')||''),b=await encode('Bearer '+secret);return timingSafeEqual(a,b);}
export default{async fetch(request,env){
 const url=new URL(request.url),internal=url.pathname.startsWith('/_internal/');
 if(internal&&!await authorized(request,env.MIGRATION_SECRET))return json({error:'Unauthorized'},401);
 const qa=env.ENVIRONMENT==='local-test';
 if(!HOSTS.has(url.hostname)&&!url.hostname.endsWith('.workers.dev')&&!qa)return json({error:'Unknown portal'},404);
 if(!qa&&!internal&&(url.protocol==='http:'||request.headers.get('x-forwarded-proto')==='http')&&HOSTS.has(url.hostname))return new Response(null,{status:308,headers:{Location:'https://'+url.hostname+url.pathname+url.search,'Strict-Transport-Security':'max-age=31536000; includeSubDomains','Cache-Control':'no-store'}});
 if(url.pathname==='/health')return json({ok:true,service:'kinnect-admin-console',hosting:'cloud'});
 if(url.pathname==='/api/console/health'&&url.searchParams.get('target')==='pc'){
  try{
   const response=await fetch(env.PC_ORIGIN+'/health',{redirect:'manual',signal:AbortSignal.timeout(3000)});
   const data=response.ok?await response.json().catch(()=>null):null;
   const ok=Boolean(response.ok&&(data===null||data.ok!==false));
   return json({ok,status:response.status,target:'pc',...(typeof data?.instanceId==='string'?{instanceId:data.instanceId}:{})},ok?200:(response.status>=400?response.status:503));
  }catch{return json({ok:false,status:503,target:'pc'},503);}
 }
 if(!internal&&!url.pathname.startsWith('/api/console/')){
  if(url.pathname==='/console'||url.pathname==='/console/')return new Response(null,{status:302,headers:{Location:'/'+url.search,'Cache-Control':'no-store'}});
  if(url.pathname==='/index.html')return new Response(null,{status:301,headers:{Location:'/'+url.search,'Cache-Control':'no-store'}});
  if(url.pathname==='/robots.txt')return new Response('User-agent: *\nDisallow: /\n',{status:200,headers:{'Content-Type':'text/plain; charset=utf-8','Cache-Control':'public, max-age=86400','X-Content-Type-Options':'nosniff'}});
  const target=new URL(request.url);if(['/','/admin','/admin/'].includes(url.pathname))target.pathname='/admin/index.html';
  const allowed=['/admin/index.html','/admin/theme-boot.js','/admin/admin.js','/admin/admin.css','/admin/wallet-tools.js','/admin/wallet-tools.css','/admin/admin-v2.css','/admin/admin-v2.js','/admin/ops-monitor.css','/admin/ops-monitor.js','/admin/mark.svg','/admin/regular.ttf','/admin/semibold.ttf'];
  if(!allowed.includes(target.pathname))return json({error:'Not found'},404);
  const response=await env.ASSETS.fetch(new Request(target,{method:request.method,headers:request.headers}));const headers=new Headers(response.headers);
  if(target.pathname.endsWith('.html')){headers.set('Content-Type','text/html; charset=utf-8');headers.set('Cache-Control','no-store, no-cache, must-revalidate');headers.set('CDN-Cache-Control','no-store');headers.set('Cloudflare-CDN-Cache-Control','no-store');headers.set('CF-Cache-Status','DYNAMIC');headers.delete('ETag');}
  else{headers.set('Cache-Control','public, max-age=31536000, immutable');headers.delete('CDN-Cache-Control');headers.delete('Cloudflare-CDN-Cache-Control');}
  headers.set('X-Kinnect-Admin-Hosting','cloud');headers.set('X-Content-Type-Options','nosniff');headers.set('Referrer-Policy','no-referrer');headers.set('Permissions-Policy','geolocation=(), microphone=(), camera=(), payment=(), usb=()');headers.set('Cross-Origin-Opener-Policy','same-origin');headers.set('Strict-Transport-Security','max-age=31536000; includeSubDomains; preload');headers.set('X-Frame-Options','DENY');headers.set('Content-Security-Policy',"default-src 'self'; script-src 'self' https://static.cloudflareinsights.com; style-src 'self'; style-src-attr 'unsafe-inline'; img-src 'self' data:; connect-src 'self' https://cloudflareinsights.com https://*.cloudflareinsights.com; frame-ancestors 'none'; base-uri 'none'; form-action 'self'");return new Response(response.body,{status:response.status,headers});
 }
 let host=HOSTS.has(url.hostname)?url.hostname:'admin.kinnect.io.vn';
 if(internal&&request.headers.get('X-Console-Portal')&&HOSTS.has(request.headers.get('X-Console-Portal')))host=request.headers.get('X-Console-Portal');
 if(internal||qa){
  const target=new URL(request.url);
  const headers=new Headers(request.headers);headers.delete('X-Console-Internal');headers.delete('X-Console-Qa');headers.set('X-Console-Internal',internal?'1':'0');headers.set('X-Console-Qa',qa?'1':'0');
  if(headers.get('Origin')===url.origin)headers.set('Origin','https://'+host);target.hostname=host;target.protocol='https:';target.port='';
  return env.CONSOLE.get(env.CONSOLE.idFromName('primary-v1')).fetch(new Request(target,{method:request.method,headers,body:['GET','HEAD'].includes(request.method)?undefined:request.body,redirect:'manual'}));
 }
 const target=new URL(url.pathname+url.search,env.PC_ORIGIN);
 const headers=new Headers(request.headers);
 headers.delete('X-Console-Internal');headers.delete('X-Console-Qa');headers.delete('X-Console-Bridge-Ts');headers.delete('X-Console-Bridge-Sig');
 const ts=String(Date.now()),sig=env.MIGRATION_SECRET?createHmac('sha256',env.MIGRATION_SECRET).update(host+':'+ts).digest('hex'):'';
 headers.set('X-Forwarded-Host',host);
 headers.set('X-Console-Portal',host);
 headers.set('X-Forwarded-Proto','https');
 if(sig){headers.set('X-Console-Bridge-Ts',ts);headers.set('X-Console-Bridge-Sig',sig);}
 if(headers.get('Origin')===url.origin)headers.set('Origin','https://'+host);
 try{
  const res=await fetch(new Request(target,{method:request.method,headers,body:['GET','HEAD'].includes(request.method)?undefined:request.body,redirect:'manual'}));
  const resHeaders=new Headers(res.headers);
  resHeaders.set('X-Kinnect-Admin-Hosting','pc-bridge');
  return new Response(res.body,{status:res.status,headers:resHeaders});
 }catch(e){
  return json({error:'Máy chủ quản trị PC tạm thời chưa phản hồi. Hãy kiểm tra kết nối.'},503);
 }
}};
export class AdminConsole extends DurableObject{
 constructor(ctx,env){super(ctx,env);this.ctx=ctx;this.env=env;this.db=durableSqlite(ctx.storage);this.instance=randomUUID();this.created=Date.now();this.current=null;this.route=null;this.db.exec('CREATE TABLE IF NOT EXISTS console_cloud_meta(key TEXT PRIMARY KEY,value TEXT NOT NULL);CREATE TABLE IF NOT EXISTS console_pc_outbox(id TEXT PRIMARY KEY,action TEXT NOT NULL,target TEXT NOT NULL,created INTEGER NOT NULL,applied INTEGER);');if(!this.db.prepare('PRAGMA table_info(console_pc_outbox)').all().some(c=>c.name==='payload'))this.db.exec('ALTER TABLE console_pc_outbox ADD COLUMN payload TEXT');}
 async fetch(request){if(!['GET','HEAD'].includes(request.method)){const bytes=await request.arrayBuffer();if(bytes.byteLength>8000000)return json({error:'Import batch too large'},413);request=new Request(request,{body:bytes});}return this.ctx.blockConcurrencyWhile(async()=>{
  const url=new URL(request.url),internal=request.headers.get('X-Console-Internal')==='1';
  if(internal&&url.pathname.startsWith('/_internal/'))return this.internal(request,url);
  if(!this.db.prepare("SELECT 1 FROM console_cloud_meta WHERE key='ready'").get())return json({error:'Cloud console is preparing its initial data.'},503);
  let pool;
  try{
   if(this.env.ENVIRONMENT==='local-test')this.current=this.localAuthority();
   else{pool=new pg.Pool({connectionString:this.env.CONSOLE_HYPERDRIVE.connectionString,max:2,connectionTimeoutMillis:8000,query_timeout:15000});this.current=createAdminAuthority('cloud',{pool,schemaManaged:true,syncContent:db=>this.syncContent(db)});}
   this.initializeRoute();
   let response;this.db.failed=false;this.db.inTransaction=true;
   try{await this.ctx.storage.transaction(async()=>{response=await runConsole(this.route,request,this.db);if(this.db.failed)throw Error('Rollback requested');});}catch{if(!response||response.status<400)response=json({error:'Chưa xác nhận được cập nhật. Vui lòng thử lại cùng mã thao tác.'},503);}
   finally{this.db.inTransaction=false;this.db.failed=false;}
   const headers=new Headers(response.headers);headers.set('X-Kinnect-Admin-Hosting','cloud');headers.set('X-Kinnect-Replica-Updated',this.db.prepare("SELECT value FROM console_cloud_meta WHERE key='replicaUpdated'").get()?.value||'0');return new Response(response.body,{status:response.status,headers});
  }catch{return json({error:'Không kết nối được dữ liệu quản trị cloud. Không sử dụng bản dữ liệu PC cũ.'},503);}
  finally{this.current=null;await pool?.end().catch(()=>{});}
 });}
 initializeRoute(){const authority=new Proxy({},{get:(_,name)=>{if(name==='then')return undefined;if(name==='walletOperations')return this.current.walletOperations;return(...args)=>this.current[name](...args);}});
  this.route=createAdminConsole(cloudSocial(this.db),{authority,databasePath:'cloud',instanceId:this.instance,persistentState:true,cloudRuntime:{operations:options=>this.operations(options),queueAction:event=>this.queueAction(event),getPcTelemetry:()=>this.getPcTelemetry()}});
 }
 async getPcTelemetry(){
  try{
   if(this.env.ENVIRONMENT==='local-test')return null;
   const r=this.env.MIGRATION_SECRET
    ?await fetch(this.env.PC_ORIGIN+'/internal/admin/status',{headers:{Authorization:'Bearer '+this.env.MIGRATION_SECRET},signal:AbortSignal.timeout(2500)})
    :await fetch(this.env.PC_ORIGIN+'/health',{signal:AbortSignal.timeout(2500)});
   if(!r.ok)return { error: 'http_' + r.status };
   const h=await r.json();
   if(h.telemetry)return h.telemetry;
   return { activeConnections: h.sockets ?? 0, activeUsers: h.visitors?.online ?? 0, heapMb: h.heapUsedMb ?? 24, uptime: h.uptime ?? null, pid: h.pid ?? null };
  }catch(e){return { error: e.message || String(e) };}
 }
 async internal(request,url){
  if(url.pathname==='/_internal/authority-check'){
   let client;try{client=new pg.Client({connectionString:this.env.CONSOLE_HYPERDRIVE.connectionString,connectionTimeoutMillis:8000});await client.connect();const result=await client.query('SELECT count(*)::int n FROM kinnect_core.users');await client.query('SELECT id FROM kinnect_core.console_wallet_operations LIMIT 0');return json({ok:true,users:result.rows[0].n});}catch(e){return json({ok:false,code:e.code||e.name,detail:String(e.message).replace(/postgres[^ ]*/gi,'[redacted]').slice(0,300)},503);}finally{await client?.end().catch(()=>{});}
  }
  if(url.pathname==='/_internal/status'){const counts={};for(const name of ALL_TABLES)if(this.hasTable(name))counts[name]=this.db.prepare('SELECT count(*) n FROM '+name).get().n;return json({ready:!!this.db.prepare("SELECT 1 FROM console_cloud_meta WHERE key='ready'").get(),hosting:'cloud',staff:counts.console_staff||0,tickets:counts.console_tickets||0,counts,replicaUpdated:Number(this.db.prepare("SELECT value FROM console_cloud_meta WHERE key='replicaUpdated'").get()?.value||0),pendingActions:this.db.prepare('SELECT count(*) n FROM console_pc_outbox WHERE applied IS NULL').get().n,imageBytes:this.hasTable('post_media')?this.db.prepare('SELECT COALESCE(sum(length(data)),0) n FROM post_media').get().n:0});}
  if(request.method!=='POST')return json({error:'Method not allowed'},405);
  if(url.pathname==='/_internal/bootstrap'){
   if(this.db.prepare("SELECT 1 FROM console_cloud_meta WHERE key='ready'").get())return json({error:'Already initialized'},409);
   const input=await request.json();try{this.ctx.storage.transactionSync(()=>{
    for(const item of input.schemas||[]){if(!ALL_TABLES.includes(item.name)||!/^CREATE TABLE/i.test(item.sql.trim())||!item.sql.includes(item.name))throw Error('Invalid schema');this.db.exec(item.sql.replace(/^CREATE TABLE /i,'CREATE TABLE IF NOT EXISTS '));}
    for(const item of input.tables||[])importRows(this.db,item.name,item.columns,item.rows,{localTest:this.env.ENVIRONMENT==='local-test'});
    if(input.final)this.db.prepare("INSERT OR REPLACE INTO console_cloud_meta VALUES('ready','1')").run();
   });return json({ok:true,ready:!!input.final});}catch(e){return json({error:'Initial import failed; batch rolled back',detail:String(e.message).slice(0,240)},400);}
  }
  if(url.pathname==='/_internal/replica'){
   if(this.db.prepare('SELECT 1 FROM console_pc_outbox WHERE applied IS NULL LIMIT 1').get())return json({error:'Pending cloud edits must be applied before refreshing replicas'},409);
   const input=await request.json();try{this.ctx.storage.transactionSync(()=>{for(const item of input.tables||[]){if(!REPLICA_TABLES.includes(item.name))throw Error();importRows(this.db,item.name,item.columns,item.rows);}this.db.prepare("INSERT OR REPLACE INTO console_cloud_meta VALUES('replicaUpdated',?)").run(String(Date.now()));});return json({ok:true});}catch{return json({error:'Replica batch rejected'},400);}
  }
  if(url.pathname==='/_internal/prune'){
   if(this.db.prepare('SELECT 1 FROM console_pc_outbox WHERE applied IS NULL LIMIT 1').get())return json({error:'Pending cloud edits'},409);
   const input=await request.json();if(!REPLICA_TABLES.includes(input.table)||!Array.isArray(input.keys)||input.keys.length>100000)return json({error:'Invalid prune request'},400);
   try{this.ctx.storage.transactionSync(()=>{const keys=tableKeys(this.db,input.table);if(!keys.length)return;const wanted=new Set(input.keys.map(k=>JSON.stringify(k)));for(const row of this.db.prepare('SELECT '+keys.join(',')+' FROM '+input.table).all()){const values=keys.map(k=>row[k]);if(!wanted.has(JSON.stringify(values)))this.db.prepare('DELETE FROM '+input.table+' WHERE '+keys.map(k=>k+'=?').join(' AND ')).run(...values);}});return json({ok:true});}catch{return json({error:'Replica reconciliation rejected'},400);}
  }
  if(url.pathname==='/_internal/actions')return json({actions:this.db.prepare('SELECT id,action,target,payload FROM console_pc_outbox WHERE applied IS NULL ORDER BY created,rowid LIMIT 100').all().map(row=>({...row,payload:row.payload?JSON.parse(row.payload):null}))});
  if(url.pathname==='/_internal/ack'){const input=await request.json();if(!Array.isArray(input.ids)||input.ids.length>100)return json({error:'Invalid ack'},400);this.ctx.storage.transactionSync(()=>{for(const id of input.ids)this.db.prepare('UPDATE console_pc_outbox SET applied=? WHERE id=?').run(Date.now(),id);});return json({ok:true});}
  return json({error:'Not found'},404);
 }
 hasTable(name){return!!this.db.prepare("SELECT 1 FROM sqlite_master WHERE type='table' AND name=?").get(name);}
 queueAction({actor,action,target}){
  let payload=null;
  if(['reputation-restore','reputation-deduct'].includes(action)){const row=this.db.prepare('SELECT * FROM reputation_logs WHERE user_id=? ORDER BY created DESC,rowid DESC LIMIT 1').get(target);if(!row)throw Error('Missing reputation event');payload={points:Math.abs(row.points_delta),reason:row.reason,actor:row.actor};}
  else if(['dismiss-reset','reset-user-password'].includes(action)){for(const row of this.db.prepare("SELECT id,status,handled FROM password_resets WHERE username=? AND status IN ('done','dismissed')").all(target))this.db.prepare('INSERT INTO console_pc_outbox(id,action,target,created,payload) VALUES(?,?,?,?,?)').run(randomUUID(),'reset-status',row.id,Date.now(),JSON.stringify(row));return;}
  else if(!['hide-post','show-post','hide-short','show-short','close-report'].includes(action))return;
  this.db.prepare('INSERT INTO console_pc_outbox(id,action,target,created,payload) VALUES(?,?,?,?,?)').run(randomUUID(),action,target,Date.now(),payload?JSON.stringify(payload):null);
 }
 async syncContent(db){if(this.env.ENVIRONMENT==='local-test')return;const target=new Request('https://kinnect-cloud-api.vuanh97nd.workers.dev/internal/feed-sync',{method:'POST',headers:{'Content-Type':'application/json','X-Kinnect-Preview':this.env.CLOUD_PREVIEW_KEY},body:JSON.stringify({posts:feedSnapshot(db),videos:videoSnapshot(db)})});const r=await this.env.CLOUD_API.fetch(target);if(!r.ok)throw Object.assign(Error('Chưa xác nhận đồng bộ nội dung app; hãy kiểm tra lại.'),{status:503});}
 async operations({path,method,body,me,send,url}){
  if(method==='GET'&&path==='/api/console/operations'){
   let pc={status:'unreachable'};try{if(this.env.ENVIRONMENT==='local-test')throw Error('Isolated test');const r=this.env.MIGRATION_SECRET?await fetch(this.env.PC_ORIGIN+'/internal/admin/status',{headers:{Authorization:'Bearer '+this.env.MIGRATION_SECRET},signal:AbortSignal.timeout(1800)}):await fetch(this.env.PC_ORIGIN+'/health',{signal:AbortSignal.timeout(1800)});const h=await r.json();pc={status:r.ok&&h.ok?'reachable':'unhealthy',pid:h.pid||null};}catch{}
   return send(200,{uptime:Math.floor((Date.now()-this.created)/1000),memoryMb:null,platform:'Cloudflare Workers + Durable Objects',maintenanceMode:false,cloudHosting:true,infrastructure:{primary:{kind:'cloud',status:'responding'},cloud:{configured:true,services:[]},defaults:{identity:'cloud',wallet:'cloud',staff:'cloud',tickets:'cloud'},failover:{adminConsole:'cloud_independent'},pc},replicaUpdated:Number(this.db.prepare("SELECT value FROM console_cloud_meta WHERE key='replicaUpdated'").get()?.value||0),database:{sizeMb:Math.round(this.ctx.storage.sql.databaseSize/1048576*10)/10,tables:this.db.prepare("SELECT count(*) n FROM sqlite_master WHERE type='table'").get().n,indexes:0,users:this.db.prepare('SELECT count(*) n FROM users').get().n,violations:0,status:'available'},ai:cloudSocial(this.db).ai.status(),services:{server:{name:'Cloud Admin Worker',status:'operational'},tunnel:{name:'PC app server',status:pc.status},sfu:{name:'Live SFU on app infrastructure',status:'not_checked'}},jobs:this.db.prepare('SELECT id,kind,state,attempts,created FROM ai_jobs ORDER BY created DESC LIMIT 50').all()});
  }
  if(path==='/api/console/operations/logs'&&method==='GET')return send(200,{logs:[{service:'cloud-admin',time:Date.now(),level:'info',msg:'Cổng quản trị đang chạy trên cloud. Nhật ký app PC phải được lấy qua kết nối máy chủ có xác thực.'}]});
  if(method==='POST'&&path==='/api/console/operations/action'){
   if(this.env.ENVIRONMENT==='local-test')return send(503,{error:'PC controls are disabled in isolated QA.'});
   if(!['admin','operations'].includes(me.role==='admin'?'admin':me.team))return send(403,{error:'Không có quyền.'});
   try{const response=await fetch(this.env.PC_ORIGIN+'/internal/admin/action',{method:'POST',headers:{'Content-Type':'application/json',Authorization:'Bearer '+this.env.MIGRATION_SECRET},body:JSON.stringify({action:body.action,actor:{id:me.id,username:me.username,name:me.name,role:me.role,team:me.team}}),signal:AbortSignal.timeout(8000)});const result=await response.json();return send(response.status,{...result,preserveSession:true,healthPath:'/api/console/health?target=pc'});}catch{return send(503,{error:'Cloud quản trị vẫn hoạt động; chưa kết nối được máy chủ app PC để thực hiện thao tác.'});}
  }
  return send(404,{error:'Không tìm thấy chức năng kỹ thuật.'});
 }
 localAuthority(){const db=this.db;if(!this.qaWallet)this.qaWallet=createConsoleWalletTools({db,replicateCredits:false});const call=(path,method,body,me={role:'admin',team:'admin',username:'qa-system'})=>this.qaWallet({path:'/wallet-tools'+path,method,body,me,url:new URL('https://admin.kinnect.io.vn/?q='+encodeURIComponent(body?.q||''))});return{
 verify:async(username,password)=>{const row=db.prepare("SELECT * FROM users WHERE username=? AND role='admin'").get(username);if(!row)return null;return scryptSync(password,row.salt,64).toString('hex')===row.password?row:null;},user:async id=>db.prepare('SELECT * FROM users WHERE id=?').get(id),users:async()=>({users:db.prepare('SELECT id,username,name,role,suspended,created FROM users').all(),total:db.prepare('SELECT count(*) n FROM users').get().n}),counts:async()=>({users:db.prepare('SELECT count(*) n FROM users').get().n,suspended:0}),
 walletOperations:{list:me=>call('','GET',undefined,me),people:q=>call('/people','GET',{q}),preview:(draft,me)=>call('/preview','POST',draft,me),confirm:(id,me)=>call('/confirm','POST',{id},me),reject:(id,reason,me)=>call('/reject','POST',{id,reason},me)},
 finance:async()=>({entries:db.prepare('SELECT w.*,u.username FROM wallet_entries w JOIN users u ON u.id=w.user_id').all(),totals:{entries:0,net_vnd:0,creator_vnd:0}}),memberLedger:async()=>({entries:[],totalCoins:0,totalVnd:0})};}

}
