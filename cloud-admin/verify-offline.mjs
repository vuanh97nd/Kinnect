import {readFileSync,writeFileSync} from 'node:fs';import {execFileSync} from 'node:child_process';import assert from 'node:assert/strict';
const origin='https://kinnect-admin-console.vuanh97nd.workers.dev',secret=JSON.parse(readFileSync('private/admin-cloud-secrets.json','utf8')).MIGRATION_SECRET;
const report={at:new Date().toISOString(),portals:[],pcOffline:false,restored:false};
const health=await(await fetch('http://127.0.0.1:3000/health')).json();assert(Number.isInteger(health.pid));
const info=JSON.parse(execFileSync('powershell.exe',['-NoProfile','-Command',`Get-CimInstance Win32_Process -Filter "ProcessId=${health.pid}" | Select-Object CommandLine | ConvertTo-Json -Compress`],{encoding:'utf8',windowsHide:true}));
assert(info.CommandLine.includes('D:\\Kinnect-Server\\server.js'));
try{
 execFileSync('powershell.exe',['-NoProfile','-Command',`Stop-Process -Id ${health.pid} -ErrorAction Stop`],{windowsHide:true});
 try{await fetch('http://127.0.0.1:3000/health',{signal:AbortSignal.timeout(1000)});throw Error('PC API still responds');}catch(e){if(e.message==='PC API still responds')throw e;report.pcOffline=true;}
 for(const portal of ['admin','hotro','kythuat','taichinh']){
  const base='https://'+portal+'.kinnect.io.vn',r=await fetch(base+'/',{signal:AbortSignal.timeout(15000)}),html=await r.text();assert.equal(r.status,200);assert.equal(r.headers.get('X-Kinnect-Admin-Hosting'),'cloud');assert(html.includes('login-form'));
  const api=await fetch(base+'/api/console/me',{signal:AbortSignal.timeout(15000)});assert.equal(api.status,401);assert.equal(api.headers.get('X-Kinnect-Admin-Hosting'),'cloud');
  const js=await fetch(base+'/admin/admin.js',{signal:AbortSignal.timeout(15000)});assert.equal(js.status,200);
  report.portals.push({portal,html:r.status,api:api.status,javascript:js.status,hosting:'cloud'});
 }
 const status=await(await fetch(origin+'/_internal/status',{headers:{Authorization:'Bearer '+secret}})).json();assert(status.ready);report.storage={ready:status.ready,staff:status.staff,tickets:status.tickets,events:status.counts.console_ticket_events};
 const pg=await fetch(origin+'/_internal/authority-check',{headers:{Authorization:'Bearer '+secret}});assert.equal(pg.status,200);assert((await pg.json()).ok);report.cloudIdentity=true;
 console.log('PC API stopped: all four admin portals, authenticated API guards, persistent storage and cloud PostgreSQL remained available.');
}finally{
 execFileSync(process.execPath,['scripts/server-manager.mjs','start-server'],{cwd:process.cwd(),windowsHide:true,stdio:'inherit'});
 const restored=await(await fetch('http://127.0.0.1:3000/health')).json();assert(restored.ok&&restored.pid!==health.pid);report.restored=true;writeFileSync('private/admin-cloud-offline-verification.json',JSON.stringify(report,null,2));console.log('App PC API restored; tunnel and SFU were not stopped.');
}
