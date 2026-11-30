export function durableSqlite(storage){
 const db={failed:false,inTransaction:false};
 const execute=(sql,args=[])=>{try{return storage.sql.exec(sql,...args.map(v=>v===undefined?null:v));}catch(e){if(db.inTransaction)db.failed=true;throw e;}};
 db.exec=sql=>{const text=String(sql).trim();if(/^(BEGIN(?: IMMEDIATE)?|COMMIT|RELEASE(?: SAVEPOINT)? \w+|SAVEPOINT \w+)\s*;?$/i.test(text))return;if(/^ROLLBACK/i.test(text)){db.failed=true;return;}execute(text);};
 db.prepare=sql=>({all:(...args)=>execute(sql,args).toArray(),get:(...args)=>execute(sql,args).toArray()[0],run:(...args)=>{const result=execute(sql,args);const changes=result.rowsWritten;return{changes,lastInsertRowid:Number(storage.sql.exec('SELECT last_insert_rowid() AS id').toArray()[0].id)};}});
 return db;
}
