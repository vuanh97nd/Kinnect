export const gardenApiPath = path => path.startsWith('/api/games/gardens/');

// Routes with a shared PostgreSQL authority.
export function sharedApiPath(path,method='GET') {
 return ['/api/login','/api/register','/api/logout','/api/conversations','/api/notifications','/api/groups','/api/call-config','/api/wallet','/api/economy','/api/live','/api/live/rooms','/api/live/gifts'].includes(path)
  || path.startsWith('/api/oauth/')
  || path.startsWith('/api/store')
  || gardenApiPath(path)
  || (path==='/api/me'&&['GET','PATCH'].includes(method))
  || (path==='/api/me/location'&&method==='PATCH')
  || ((path==='/api/me/avatar'||path==='/api/me/cover')&&method==='POST')
  || (path==='/api/devices/push'&&['POST','DELETE'].includes(method))
  || (path==='/api/push/decline'&&method==='POST')
  || (path==='/api/reports'&&method==='POST')
  || (path==='/api/blocks'&&method==='GET')
  || (path==='/api/bookmarks'&&method==='GET')
  || (method==='GET'&&['/api/friends','/api/friend-requests','/api/friend-suggestions','/api/discover'].includes(path))
  || (method==='GET'&&/^\/api\/users\/[^/]+(?:\/(avatar|cover|stats|followers|following))?$/.test(path))
  || /^\/api\/users\/[^/]+\/(messages|block|follow|friend-request|friend-request\/respond|friendship)$/.test(path)
  || /^\/api\/groups\/[^/]+(?:\/(messages|leave|members|roles))?$/.test(path)
  || /^\/api\/chat-messages\/(?:direct|group)\/[^/]+(?:\/(?:reaction|pin|recall))?$/.test(path)
  || /^\/api\/chat-preferences\/(?:direct|group)\/[^/]+$/.test(path)
  || (method==='GET'&&/^\/api\/groups\/[^/]+\/call$/.test(path))
  || (['GET','POST'].includes(method)&&['/api/posts','/api/shorts'].includes(path))
  || (['PATCH','DELETE'].includes(method)&&/^\/api\/(?:posts|shorts)\/[^/]+$/.test(path))
  || (['GET','POST','PATCH','DELETE'].includes(method)&&/^\/api\/posts\/[^/]+\/(?:like|reactions|comments(?:\/[^/]+(?:\/reaction)?)?|bookmark|share)$/.test(path))
  || (['GET','POST','PATCH','DELETE'].includes(method)&&/^\/api\/shorts\/[^/]+\/(?:like|comments(?:\/[^/]+(?:\/reaction)?)?)$/.test(path))
  || (['GET','HEAD'].includes(method)&&(/^\/api\/chat-attachments\/[^/]+$/.test(path)||/^\/api\/posts\/[^/]+\/media$/.test(path)||/^\/api\/shorts\/[^/]+\/video$/.test(path)));
}
