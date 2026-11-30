import {readFileSync,writeFileSync} from 'node:fs';import {execFileSync} from 'node:child_process';
const secrets=JSON.parse(readFileSync('private/admin-cloud-secrets.json','utf8'));
const file='private/admin-cloud.json';writeFileSync(file,JSON.stringify({origin:'https://kinnect-admin-console.vuanh97nd.workers.dev',secret:secrets.MIGRATION_SECRET}));
execFileSync('icacls.exe',[file,'/inheritance:r','/grant:r',process.env.USERDOMAIN+'\\'+process.env.USERNAME+':F','SYSTEM:F'],{stdio:'ignore',windowsHide:true});console.log('PC cloud bridge configured privately.');
