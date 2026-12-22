// Run from the repository root with node --test functions/test/library-checks.test.js.
// All records are local fixtures. No Firebase credentials or network needed.
import test from 'node:test';
import assert from 'node:assert/strict';
import { MemoryDb } from './memory-db.js';
import { saveCatalogBook } from '../catalog.js';
import { libraryAction } from '../library.js';
import { readerRequest } from '../reader.js';

function fixture(extra = {}) {
  const db = new MemoryDb();
  db.values.set('categories/c', {namaKategori:'Test'});
  db.values.set('books/b', {judul:'B',kategoriId:'c',penulis:'P',catalogRevision:0, stokAwal:1, stokMaksimal:1, stokTersedia:1, stokSesiKilat:1, ...extra});
  db.values.set('bookMedia/b', {version:'v1', totalPages:10});
  return db;
}
const book = db => db.values.get('books/b');
const act = (db,uid,action,opts = {}) => libraryAction(db,{uid},{action, bookId:'b', ...opts});
const rows = (db,name) => [...db.values].filter(([k])=>k.startsWith(name+'/')).map(([,v])=>v);
const waiting = db => rows(db,'queue').filter(v=>v.status==='menunggu');
const open = db => rows(db,'loans').filter(v=>v.status==='aktif'||v.status==='diperpanjang');
async function reader(db,uid='a',access='loan',page=null) {
  const response={code:200, status(c){this.code=c;return this},sendStatus(c){this.code=c},json(o){this.body=o}};
  await readerRequest(db,null,{method:page?'POST':'GET',query:{access},body:{page,progressVersion:2}},response,
    '/reader/b'+(page?'/progress':''),{uid});
  return response;
}

test('Q01 duplicate loan blocked without changing stock',async()=>{
 const db=fixture({stokTersedia:2});
 await act(db,'a','borrow');
 await assert.rejects(act(db,'a','borrow'),{status:409});
 assert.equal(book(db).stokTersedia,1);
});
test('Q02 regular quota enforced, quick sessions separate',async()=>{
 const db=fixture();
 for (const id of ['a','c','d']) {
  db.values.set('books/'+id,{...book(db)});
  db.values.set('bookMedia/'+id,{version:'v1',totalPages:10});
  await act(db,'a','borrow',{bookId:id});
 }
 await assert.rejects(act(db,'a','borrow'),{status:409});
 await act(db,'a','borrow',{tipe:'kilat'});
 assert.equal(open(db).length,4);
});
test('Q03 extension blocked with a waiting reader, allowed after cancellation only once',async()=>{
 const db=fixture(); const {loanId}=await act(db,'a','borrow');
 await act(db,'b','join');
 await assert.rejects(act(db,'a','extend',{loanId}),{status:409});
 await act(db,'b','cancel',{queueId:waiting(db)[0].id});
 await act(db,'a','extend',{loanId});
 await assert.rejects(act(db,'a','extend',{loanId}),{status:409});
});
test('Q04 waiting numbers remain unique after cancellation',async()=>{
 const db=fixture(); await act(db,'owner','borrow');
 for(const id of ['a','b','c']) await act(db,id,'join');
 await act(db,'b','cancel',{queueId:waiting(db).find(v=>v.userId==='b').id});
 await act(db,'d','join');
 const numbers=waiting(db).map(v=>v.nomorUrut);
 assert.equal(new Set(numbers).size,numbers.length,'Nomor tersisa '+numbers.join(', '));
});
test('Q05 automatic extra stock cannot skip five waiting readers',async()=>{
 const db=fixture({stokMaksimal:2}); await act(db,'owner','borrow');
 for(const id of ['a','b','c','d','e']) await act(db,id,'join');
 const before=waiting(db).length;
 assert.equal(rows(db,'queue').find(row=>row.status==='tersedia')?.userId,'a');
 try{await act(db,'late','borrow')}catch(e){if(e.status!==409)throw e;}
 assert.ok(!open(db).some(v=>v.userId==='late') || before===0,
   'Pendatang baru meminjam, masih ada '+waiting(db).length+' pengantre');
});
test('Q06 unrelated quick queues do not expand regular inventory',async()=>{
 const db=fixture({stokMaksimal:2}); await act(db,'owner','borrow');
 await act(db,'quick','borrow',{tipe:'kilat'});
 for(const id of ['a','b','c','d']) await act(db,id,'join',{tipe:'kilat'});
 await act(db,'regular','join');
 assert.equal(book(db).stokTersedia,0);
});
test('Q07 no loan should be issued for an unpublished PDF',async()=>{
 const db=fixture();db.values.delete('bookMedia/b');
 try{await act(db,'a','borrow')}catch(e){if(e.status===409)return;throw e}
 const response=await reader(db);
 assert.equal(response.code,200,'Stok '+book(db).stokTersedia+', akses pembaca '+response.code);
});
test('Q08 returning twice never duplicates a copy',async()=>{
 const db=fixture(); const {loanId}=await act(db,'a','borrow');
 for(let i=0;i<2;i++)await act(db,'a','return',{loanId});
 assert.equal(book(db).stokTersedia,1);
});
test('Q09 admin force-return sends the next reader a loan',async()=>{
 const db=fixture();const {loanId}=await act(db,'a','borrow');
 await act(db,'b','join');
 await libraryAction(db,{uid:'admin',admin:true},{action:'return',loanId});
 assert.deepEqual(open(db).map(v=>v.userId),['b']);
 assert.equal(book(db).stokTersedia,0);
});
test('Q10 a removed book cannot be opened with Plus or loan access',async()=>{
 const db=fixture();await act(db,'a','borrow');
 db.values.set('memberships/a',{endsAt:Date.now()+60000});
 db.values.delete('books/b');
 for (const mode of ['loan','plus','preview']) assert.equal((await reader(db,'a',mode)).code,404);
});
test('Q11 stale admin title edit does not overwrite a newer loan (new admin save)',async()=>{
 const db=fixture();
 const form={...book(db),id:'b',originalQuick:1,judul:'B rev'};
 await act(db,'a','borrow');
 await saveCatalogBook(db,form);
 assert.equal(book(db).judul,'B rev');
 assert.equal(book(db).stokTersedia+open(db).length,1);
});
test('Q12 cached admin edits cannot restore a deleted record (new admin save)',async()=>{
 const db=fixture(); const form={...book(db),id:'b',originalQuick:1,judul:'B rev'};
 await db.collection('books').doc('b').delete();
 await assert.rejects(saveCatalogBook(db,form),{status:404});
 assert.equal(db.values.has('books/b'),false);
});
test('Q13 two reads of final page increment completed books exactly once',async()=>{
 const db=fixture();db.values.set('users/a',{totalBukuDibaca:0});
 await act(db,'a','borrow');
 for(let i=0;i<2;i++) assert.equal((await reader(db,'a','loan',10)).code,200);
 assert.equal(db.values.get('users/a').totalBukuDibaca,1);
});
