import http from 'node:http';import assert from 'node:assert/strict';
const base=process.env.CLOUD_QA_ORIGIN||'http://127.0.0.1:3111';
async function call(path,{portal='admin',method='GET',body,cookie}={}){
 const data=body?JSON.stringify(body):null,host=portal+'.kinnect.io.vn';
 return new Promise((ok,bad)=>{const r=http.request(base+'/api/console/'+path,{method,headers:{Host:host,Origin:'https://'+host,...(data?{'Content-Type':'application/json','Content-Length':Buffer.byteLength(data)}:{}),...(cookie?{Cookie:cookie}:{})}},res=>{const chunks=[];res.on('data',c=>chunks.push(c));res.on('end',()=>{const raw=Buffer.concat(chunks).toString();let body;try{body=JSON.parse(raw);}catch{body={raw:raw.slice(0,100)};}ok({status:res.statusCode,body,cookie:res.headers['set-cookie']?.[0].split(';')[0]});});});r.on('error',bad);r.end(data);});
}
const login=await call('login',{method:'POST',body:{username:'qa_admin',password:'Local-cloud-test-only-2026!'}});assert.equal(login.status,200,JSON.stringify(login.body));const root=login.cookie;
const staff={};const suffix=String(Date.now()).slice(-7);
for(const [team,portal]of [['support','hotro'],['operations','kythuat'],['finance','taichinh']]){
 const username='qa_'+team+'_'+suffix;
 const created=await call('team',{cookie:root,method:'POST',body:{action:'create',username,name:'Isolated QA '+team,team}});assert.equal(created.status,200,JSON.stringify(created.body));
 const auth=await call('login',{portal,method:'POST',body:{username,password:created.body.temporaryPassword}});assert.equal(auth.status,200);assert(auth.body.user.mustChange);
 assert.equal((await call('password',{portal,cookie:auth.cookie,method:'POST',body:{current:created.body.temporaryPassword,password:'QA-new-staff-password-2026!'}})).status,200);
 const next=await call('login',{portal,method:'POST',body:{username,password:'QA-new-staff-password-2026!'}});assert.equal(next.status,200);staff[team]={portal,cookie:next.cookie};
 assert.equal((await call('team',staff[team])).status,403);
}
for(const endpoint of ['overview','users','reports','content','operations','finance','wallet-tools','messages','tickets','teams','reputation/overview']){const r=await call(endpoint,{cookie:root});assert.equal(r.status,200,endpoint+': '+JSON.stringify(r.body));}
assert.equal((await call('users',staff.operations)).status,403);assert.equal((await call('finance',staff.support)).status,403);assert.equal((await call('reports',staff.finance)).status,403);
const ticket=await call('tickets',{...staff.support,method:'POST',body:{subject:'Cloud QA case',description:'Isolated transfer verification',team:'support',priority:'normal',member:'qa_member'}});assert.equal(ticket.status,200,JSON.stringify(ticket.body));
const draft=await call('wallet-tools/preview',{cookie:root,method:'POST',body:{kind:'gift',title:'Isolated QA gift',coins:10,userIds:['qa-member'],all:false,reason:'Isolated fixture only verification'}});assert.equal(draft.status,200,JSON.stringify(draft.body));
assert.equal((await call('wallet-tools/confirm',{...staff.finance,method:'POST',body:{id:draft.body.operation.id}})).status,403);
const confirm=await call('wallet-tools/confirm',{cookie:root,method:'POST',body:{id:draft.body.operation.id}});assert.equal(confirm.status,200,JSON.stringify(confirm.body));assert.equal(confirm.body.operation.state,'done');
const duplicate=await call('wallet-tools/confirm',{cookie:root,method:'POST',body:{id:draft.body.operation.id}});assert.equal(duplicate.status,200);assert(duplicate.body.duplicate);
const member=await call('member-360/qa_member',{cookie:root});assert.equal(member.status,200,JSON.stringify(member.body));assert.equal(member.body.user.password,undefined);
const paid=await call('wallet-tools/preview',{...staff.finance,method:'POST',body:{kind:'paid_correction',title:'Isolated QA paid correction',coins:20,userIds:['qa-member'],all:false,reference:'qa-payment-'+suffix,reason:'Isolated finance proposal verification'}});assert.equal(paid.status,200,JSON.stringify(paid.body));assert.equal((await call('wallet-tools/confirm',{cookie:root,method:'POST',body:{id:paid.body.operation.id}})).status,200);
console.log('Cloud Durable Object QA passed: root login, staff creation/password rotation, three portal isolation, core screens, tickets, gift proposal/admin approval/idempotence; fixture data only.');
