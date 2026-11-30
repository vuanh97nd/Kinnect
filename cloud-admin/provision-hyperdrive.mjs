import {execFileSync} from 'node:child_process';import {readFileSync,writeFileSync} from 'node:fs';
const wrangler='C:/Users/ANH/AppData/Local/npm-cache/_npx/32026684e21afda6/node_modules/wrangler/bin/wrangler.js';
const config=JSON.parse(readFileSync('cloud-admin/wrangler.jsonc','utf8'));
if(config.hyperdrive?.length){console.log('Console Hyperdrive already configured.');process.exit(0);}
const secret=JSON.parse(readFileSync('private/admin-cloud-secrets.json','utf8'));
try{
 const output=execFileSync(process.execPath,[wrangler,'hyperdrive','create','kinnect-admin-console','--connection-string',secret.CONSOLE_PG_URL,'--caching-disabled','--sslmode','verify-full','--ca-certificate-id','5b448ad4-fb0a-4b8d-bac0-a2c4b964ae3a','--origin-connection-limit','5','--config','cloud-admin/wrangler.jsonc'],{encoding:'utf8',windowsHide:true,stdio:['ignore','pipe','pipe']});
 const match=output.match(/"id":\s*"([a-f0-9]{32})"/);if(!match)throw Error('No config id returned');
 config.hyperdrive=[{binding:'CONSOLE_HYPERDRIVE',id:match[1]}];config.preview_urls=false;writeFileSync('cloud-admin/wrangler.jsonc',JSON.stringify(config,null,2));console.log('Console Hyperdrive provisioned with dedicated role, verified TLS and caching disabled.');
}catch(e){console.error('Hyperdrive provisioning failed:',e.status||e.message);process.exitCode=1;}
