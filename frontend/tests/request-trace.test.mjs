import test from 'node:test';
import assert from 'node:assert/strict';
import { AxiosHeaders, AxiosError } from 'axios';
import { createTraceId, ensureRequestTrace } from '../lib/api/trace.ts';
import { normalizeApiError } from '../lib/api/error.ts';
import { loadExamPaper } from '../features/exam/load-paper.ts';

test('new requests receive different trace IDs without secure-context randomUUID', t => {
  t.mock.getter(globalThis, 'crypto', () => undefined);
  const ids=Array.from({length:100},()=>createTraceId());
  assert.equal(new Set(ids).size,100);
  ids.forEach(id=>assert.match(id,/^[a-f0-9]{32}$/));
});
test('headers preserve explicit IDs case-insensitively and replace unsafe IDs',()=>{
  const headers=new AxiosHeaders({'x-trace-id':'existing-trace'});
  assert.equal(ensureRequestTrace(headers),'existing-trace');
  headers.set('X-Trace-Id','invalid\ntrace');
  assert.match(ensureRequestTrace(headers),/^[a-f0-9]{32}$/);
});
test('timeout errors retain outgoing trace and server trace takes precedence',()=>{
  const config={headers:new AxiosHeaders({'X-Trace-Id':'outgoing'})};
  const timeout=new AxiosError('timeout','ECONNABORTED',config);
  assert.equal(normalizeApiError(timeout).traceId,'outgoing');
  const failure=new AxiosError('failed','ERR_BAD_RESPONSE',config,null,{status:500,headers:{'x-trace-id':'response'},data:{traceId:'server'}});
  assert.equal(normalizeApiError(failure).traceId,'server');
});
test('direct exam fetch also carries a trace ID', async t=>{
  let headers;
  t.mock.method(globalThis,'fetch',async(_url,options)=>{headers=options.headers;return {ok:true,json:async()=>({success:true,data:{questions:[]}})};});
  await loadExamPaper('1');assert.match(headers['X-Trace-Id'],/^[a-f0-9]{32}$/);
});
