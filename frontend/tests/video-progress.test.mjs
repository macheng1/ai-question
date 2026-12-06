import test from 'node:test';
import assert from 'node:assert/strict';
import { createVideoProgressTracker, retryVideoSave } from '../features/trainings/video-progress.ts';

test('delayed foreground events still credit continuous playback through the end', () => {
 const t=createVideoProgressTracker(10,10000);t.start(10,10000);
 t.sample(14,14000);assert.equal(t.position(),14);
 t.sample(100,100000);assert.equal(t.position(),100);
});
test('seeking cannot claim unseen time, including after a long pause', () => {
 const t=createVideoProgressTracker(10,0);t.start(10,0);t.stop(11,1000);
 assert.equal(t.seek(90,100000,false),11);
 t.start(11,100000);t.sample(12,101000);assert.equal(t.position(),12);
});
test('replaying earlier footage does not spend old elapsed time to skip ahead', () => {
 const t=createVideoProgressTracker(50,0);assert.equal(t.seek(10,0,false),10);
 t.start(10,0);t.sample(11,1000);assert.equal(t.position(),50);
 assert.equal(t.seek(80,2000,false),50);
});
test('completed videos permit seeking; authoritative reset restores latest confirmed position', () => {
 const t=createVideoProgressTracker(30,0);assert.equal(t.seek(90,0,true),90);
 t.reset(45,1000);assert.equal(t.position(),45);
});
test('transient failure retries the same payload and succeeds without terminal failure', async () => {
 let n=0;const payload={requestId:'same'};const sent=[];
 const value=await retryVideoSave(async()=>{sent.push(payload);if(++n<3)throw new TypeError('offline');return 7;},{wait:async()=>{},active:()=>true});
 assert.equal(value,7);assert.equal(n,3);assert.ok(sent.every(p=>p===payload));
});
test('validation failures are not retried and persistent network errors are bounded', async () => {
 let n=0;await assert.rejects(retryVideoSave(async()=>{n++;throw Object.assign(new Error('invalid'),{status:400});},{wait:async()=>{},active:()=>true}));assert.equal(n,1);
 n=0;await assert.rejects(retryVideoSave(async()=>{n++;throw new TypeError('offline');},{wait:async()=>{},active:()=>true}));assert.equal(n,3);
});
test('disposed player cannot retry or acknowledge a late response', async () => {
 let active=true,resolve;let n=0;
 const p=retryVideoSave(async()=>{n++;return await new Promise(r=>resolve=r);},{wait:async()=>{},active:()=>active});
 active=false;resolve(1);await assert.rejects(p);assert.equal(n,1);
});

test('playing event slightly after resume does not strand the frontier',()=>{
 const t=createVideoProgressTracker(10,0);t.start(10.2,1000);t.sample(11,2000);assert.equal(t.position(),11);
});

// The backend receives a monotonic frontier, not replayed segments.
test('replay crossing the saved frontier only exposes the newly watched tail',()=>{
 const t=createVideoProgressTracker(30,0);
 assert.equal(t.seek(10,0,false),10);t.start(10,0);
 t.sample(20,10000);assert.equal(t.position(),30);
 t.sample(30,20000);assert.equal(t.position(),30);
 t.sample(35,25000);assert.equal(t.position(),35);
 t.stop(35,25000);t.start(35,600000);
 t.sample(40,605000);assert.equal(t.position(),40);
});
