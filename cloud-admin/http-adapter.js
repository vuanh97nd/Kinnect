import {EventEmitter} from 'node:events';
export async function runConsole(route,request,db){
 const url=new URL(request.url),bytes=new Uint8Array(await request.arrayBuffer());
 const req={method:request.method,url:url.pathname+url.search,headers:Object.fromEntries(request.headers),socket:{remoteAddress:request.headers.get('CF-Connecting-IP')||'cloud'},async *[Symbol.asyncIterator](){if(bytes.length)yield bytes;}};
 req.headers.host=url.host;
 const res=new EventEmitter();res.statusCode=200;res.headers={};res.writeHead=(status,headers)=>{res.statusCode=status;res.headers=headers;return res;};res.end=body=>{res.body=body===undefined?null:body;res.emit('finish');};
 const matched=await route(req,res);if(!matched)return new Response('Not found',{status:404});
 return new Response(res.body,{status:res.statusCode,headers:res.headers});
}
