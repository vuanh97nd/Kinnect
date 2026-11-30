import {readFileSync,writeFileSync,mkdirSync,existsSync} from 'node:fs';
import {randomBytes} from 'node:crypto';
import {execFileSync} from 'node:child_process';
import pg from '../cloud-api/node_modules/pg/lib/index.js';
import {postgresOptions} from '../lib/cloud-postgres.js';
import {CONSOLE_WALLET_SCHEMA} from '../lib/postgres-wallet-operations.js';
const config=Object.fromEntries(readFileSync('cloud-db.env','utf8').split(/\r?\n/).filter(x=>x&&!x.startsWith('#')).map(x=>{const i=x.indexOf('=');return[x.slice(0,i),x.slice(i+1)];}));
mkdirSync('private',{recursive:true});
const filename='private/admin-cloud-secrets.json';
let secrets;if(existsSync(filename))secrets=JSON.parse(readFileSync(filename,'utf8'));else{
 const options=postgresOptions(config),url=new URL(options.connectionString);url.username='kinnect_admin_console'+(url.username.includes('.')?'.'+url.username.split('.').slice(1).join('.'): '');url.password=randomBytes(36).toString('base64url');
 secrets={CONSOLE_PG_URL:url.toString(),CONSOLE_PG_CA:options.ssl.ca,MIGRATION_SECRET:randomBytes(48).toString('base64url'),CLOUD_PREVIEW_KEY:JSON.parse(readFileSync('cloud-api-server.env','utf8')).PREVIEW_KEY};
 writeFileSync(filename,JSON.stringify(secrets));
}
for(const file of [filename])execFileSync('icacls.exe',[file,'/inheritance:r','/grant:r',process.env.USERDOMAIN+'\\'+process.env.USERNAME+':F','SYSTEM:F'],{stdio:'ignore',windowsHide:true});
const originalUser=new URL(postgresOptions(config).connectionString).username;const secretURL=new URL(secrets.CONSOLE_PG_URL);secretURL.username='kinnect_admin_console'+(originalUser.includes('.')?'.'+originalUser.split('.').slice(1).join('.'): '');secrets.CONSOLE_PG_URL=secretURL.toString();writeFileSync(filename,JSON.stringify(secrets));
const db=new pg.Client(postgresOptions(config));await db.connect();
try{
 await db.query('BEGIN');await db.query(CONSOLE_WALLET_SCHEMA);
 const role='kinnect_admin_console',password=new URL(secrets.CONSOLE_PG_URL).password;
 const exists=(await db.query('SELECT 1 FROM pg_roles WHERE rolname=$1',[role])).rowCount;
 if(!exists)await db.query(`CREATE ROLE ${role} LOGIN PASSWORD '${password}' NOSUPERUSER NOCREATEDB NOCREATEROLE NOINHERIT`);
 await db.query(`GRANT USAGE ON SCHEMA kinnect_core TO ${role};
 GRANT SELECT ON kinnect_core.users,kinnect_core.wallet_entries,kinnect_core.economy_config TO ${role};
 GRANT UPDATE(suspended,password,salt) ON kinnect_core.users TO ${role};
 GRANT DELETE ON kinnect_core.sessions TO ${role};
 GRANT SELECT(user_id) ON kinnect_core.sessions TO ${role};
 GRANT INSERT ON kinnect_core.wallet_entries TO ${role};
 GRANT SELECT,INSERT,UPDATE ON kinnect_core.console_wallet_operations TO ${role};
 ALTER TABLE kinnect_core.users ENABLE ROW LEVEL SECURITY;
 ALTER TABLE kinnect_core.wallet_entries ENABLE ROW LEVEL SECURITY;
 ALTER TABLE kinnect_core.sessions ENABLE ROW LEVEL SECURITY;
 ALTER TABLE kinnect_core.economy_config ENABLE ROW LEVEL SECURITY;`);
 const policy=async(table,name,command,condition)=>{await db.query(`DROP POLICY IF EXISTS ${name} ON kinnect_core.${table}`);await db.query(`CREATE POLICY ${name} ON kinnect_core.${table} FOR ${command} TO ${role} ${condition}`);};
 await policy('users','console_read','SELECT','USING(true)');
 await policy('users','console_update','UPDATE',"USING(role='user') WITH CHECK(role='user')");
 await policy('wallet_entries','console_read','SELECT','USING(true)');
 await policy('wallet_entries','console_insert','INSERT',"WITH CHECK(coins BETWEEN 1 AND 1000000 AND net_vnd=0 AND creator_vnd=0 AND platform_vnd=0 AND ((kind='admin_trial' AND reference LIKE 'console-gift:%') OR (kind='coin_purchase' AND reference LIKE 'console-paid:%')) AND EXISTS(SELECT 1 FROM kinnect_core.users WHERE id=user_id AND role='user' AND suspended=0))");
 await policy('sessions','console_delete','DELETE',"USING(EXISTS(SELECT 1 FROM kinnect_core.users WHERE id=user_id AND role='user'))");
 await policy('sessions','console_session_owner','SELECT',"USING(EXISTS(SELECT 1 FROM kinnect_core.users WHERE id=user_id AND role='user'))");
 await policy('economy_config','console_read','SELECT','USING(true)');
 await policy('console_wallet_operations','console_access','ALL','USING(true) WITH CHECK(true)');
 await db.query('COMMIT');console.log('Dedicated cloud console role provisioned; credentials stored privately.');
}catch(e){await db.query('ROLLBACK');console.error('Provisioning failed:',e.code||e.name);process.exitCode=1;}finally{await db.end();}
if(!process.exitCode){
 const client=new pg.Client({connectionString:secrets.CONSOLE_PG_URL,ssl:{ca:secrets.CONSOLE_PG_CA,rejectUnauthorized:true}});await client.connect();
 try{const r=await client.query('SELECT count(*)::int n FROM kinnect_core.users');await client.query('SELECT id FROM kinnect_core.console_wallet_operations LIMIT 0');console.log('Dedicated role verified; user count:',r.rows[0].n);}finally{await client.end();}
}
