// Isolated fixture for queries used by the real adminReport and readerRequest handlers.
import test from 'node:test';
import assert from 'node:assert/strict';
import { adminReport } from '../reports.js';
import { readerRequest } from '../reader.js';
import { createApiHandler } from '../http-api.js';
import { createLocalApp } from '../local-app.js';

const day = 86400000;
const t = Date.parse('2026-12-22T00:00:00+07:00');
const period = {start:'2026-12-22', end:'2026-12-22'};
function dataStore(data) {
  const operations = {
    '==':(a,b)=>a===b, in:(a,b)=>b.includes(a),
    '>':(a,b)=>a>b, '>=':(a,b)=>a>=b, '<':(a,b)=>a<b, '<=':(a,b)=>a<=b
  };
  function query(list) {
    return {
      where(field,op,val){return query(list.filter(row=>operations[op](row[field],val)))},
      limit(count){return query(list.slice(0,count))},
      orderBy(field,dir){return query(list.filter(row=>field in row).sort((a,b)=>dir==='desc'?b[field]-a[field]:a[field]-b[field]))},
      count(){return {get:async()=>({data:()=>({count:list.length})})}},
      async get(){return {size:list.length, docs:list.map(row=>({id:row.id,data:()=>row,get:key=>row[key]}))}},
      doc(id){return {collection:name=>query(data[name]||[]),get:async()=>({get:key=>list.find(row=>row.id===id)?.[key]})}}
    }
  }
  return {collection:name=>query(data[name]||[])};
}

test('R01 library totals for WIB date, stock activity and distinct Plus readers', async()=>{
  const db=dataStore({loans:[
    {bookId:'b',judulBuku:'B',tanggalPinjam:t,tanggalKembali:t+1,status:'dikembalikan'},
    {bookId:'b',judulBuku:'B',tanggalPinjam:t+day-1,tipe:'kilat',status:'aktif',tanggalJatuhTempo:t+2*day},
    {bookId:'c',tanggalPinjam:t+day,status:'dikembalikan'},
    {bookId:'d',tanggalPinjam:t-10,status:'aktif',tanggalJatuhTempo:t}
  ],queue:[{status:'menunggu'},{status:'dipinjam'}],
  readingEvents:[{uid:'one',startedAt:t},{uid:'one',startedAt:t+1},{uid:'two',startedAt:t+2}]});
  const report=await adminReport(db,{...period,tab:'library'},t+day);
  assert.deepEqual(report.metrics.map(m=>m.value),[1,1,1,1,1,1,2]);
  assert.deepEqual(report.rows,[['B','Peminjaman','2']]);
});
test('R02 sandbox totals, renewals, refunds and exclusion of other modes',async()=>{
  const base={mode:'sandbox',createdAt:t,paidAt:t+1,activatedAt:t+2,status:'paid',amount:5000,totalAmount:5025};
  const db=dataStore({paymentOrders:[
    {...base,id:'a',firstPurchase:true},{...base,id:'b'},
    {...base,id:'c',mode:'live'},{id:'d',mode:'sandbox',createdAt:t,status:'pending'}
  ],memberships:[{endsAt:t+day},{endsAt:t+10*day},{endsAt:t}],
  paymentRefunds:[{mode:'sandbox',amount:1000,refundedAt:t}]});
  const report=await adminReport(db,{...period,tab:'plus'},t);
  assert.deepEqual(report.metrics.slice(0,9).map(m=>m.value),[2,1,1,1,2,1,0,10050,1000]);
  assert.equal(report.rows.length,3);
});
test('R03 invalid dates and tabs rejected',async()=>{
  for(const opt of [{...period,tab:'x'},{...period,tab:'library',start:'2026-02-31'},{...period,tab:'plus',end:'2026-12-21'}])
    await assert.rejects(adminReport(dataStore({}),opt,t),/Tanggal|Jenis laporan|Pilih rentang/);
});
test('R04 report above 5000 rows rejected explicitly',async()=>{
  const db=dataStore({loans:Array.from({length:5001},()=>({tanggalPinjam:t}))});
  await assert.rejects(adminReport(db,{...period,tab:'library'},t),/Data terlalu banyak/);
});
test('R05 report access and price settings follow account role on local server',async ctx=>{
  const app=createLocalApp(createApiHandler({db:dataStore({}),verifyIdToken:async uid=>({uid,admin:uid==='admin'}),
    createPayments:()=>({mode:'sandbox',pricing:()=>({price:5000})})}));
  const server=app.listen(0,'127.0.0.1');
  await new Promise(resolve=>server.once('listening',resolve));
  ctx.after(()=>new Promise(resolve=>server.close(resolve)));
  for (const path of ['/reports?tab=library&start=2026-12-22&end=2026-12-22','/admin/plus/price']){
    for(const [uid,code] of [['',401],['member',403],['admin',200]]){
      const res=await fetch('http://127.0.0.1:'+server.address().port+path,{headers:uid?{Authorization:'Bearer '+uid}:{}});
      assert.equal(res.status,code);await res.text();
    }
  }
});
test('R06 old Plus book still qualifies outside the 30 most recent books',async()=>{
 const books=Array.from({length:31},(_,i)=>({id:'b'+i,plusUpdatedAt:t+i,totalPages:8,coverUrl:'cover'}));
 const db=dataStore({books});
 const res={json(data){this.body=data}};
 await readerRequest(db,null,{method:'GET'},res,'/reader/history',{uid:'reader'});
 assert.equal(res.body.books.length,30);
 assert.equal(res.body.books.some(book=>book.id==='b0'),false);
 for(const id of ['b0','unread']){
   await readerRequest(db,null,{method:'GET'},res,'/reader/'+id+'/review-eligibility',{uid:'reader'});
   assert.equal(res.body.readWithPlus,id==='b0');
 }
});
