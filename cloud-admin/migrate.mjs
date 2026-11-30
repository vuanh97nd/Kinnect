import {DatabaseSync,backup} from 'node:sqlite';import {readFileSync,writeFileSync,mkdirSync} from 'node:fs';import {execFileSync} from 'node:child_process';
import {consoleSnapshot} from './export.js';
const secret=JSON.parse(readFileSync('private/admin-cloud-secrets.json','utf8')).MIGRATION_SECRET;
const origin='https://kinnect-admin-console.vuanh97nd.workers.dev';
const request=async(path,body)=>{const r=await fetch(origin+'/_internal/'+path,{method:body===undefined?'GET':'POST',headers:{Authorization:'Bearer '+secret,'Content-Type':'application/json'},body:body===undefined?undefined:JSON.stringify(body),signal:AbortSignal.timeout(120000)});const data=await r.json();if(!r.ok)throw Error(path+': '+JSON.stringify(data));return data;};
const status=await request('status');if(status.ready){console.log('Already migrated:',JSON.stringify(status));process.exit(0);}
const pg=await request('authority-check');if(!pg.ok)throw Error('Cloud identity unavailable');console.log('Cloud PostgreSQL verified:',pg.users,'users');
const db=new DatabaseSync('data/kinnect.sqlite',{readOnly:true});mkdirSync('data/backups',{recursive:true});const backupFile='data/backups/admin-before-cloud-'+Date.now()+'.sqlite';await backup(db,backupFile);
console.log('Source backup verified');const snapshot=consoleSnapshot(db,{owned:true});db.close();console.log('Prepared schema:',snapshot.schemas.length,'tables');
await request('bootstrap',{schemas:snapshot.schemas});console.log('Cloud schema imported');
const counts={};for(const table of snapshot.tables){if(table.name==='post_media'&&status.counts?.post_media===table.rows.length&&status.imageBytes===table.rows.reduce((sum,row)=>sum+Buffer.from(row[table.columns.indexOf('data')].__blob,'base64').length,0)){counts[table.name]=table.rows.length;console.log('Previously imported media verified by count and byte total');continue;}let rows=[],bytes=0;for(const row of table.rows){const size=JSON.stringify(row).length;if(rows.length&&(bytes+size>400000||rows.length>=100)){await request('bootstrap',{tables:[{...table,rows}]});console.log('Imported batch',table.name,rows.length);rows=[];bytes=0;}rows.push(row);bytes+=size;}if(rows.length)await request('bootstrap',{tables:[{...table,rows}]});counts[table.name]=table.rows.length;console.log('Imported',table.name,table.rows.length);}
await request('bootstrap',{final:true});const after=await request('status');
if(after.staff!==counts.console_staff||after.tickets!==counts.console_tickets)throw Error('Migration count mismatch');
writeFileSync('private/admin-cloud-migration.json',JSON.stringify({at:new Date().toISOString(),origin,backupFile,counts,status:after},null,2));
console.log('Migrated cloud console:',JSON.stringify(after));console.log('Migrated source counts:',JSON.stringify(counts));
