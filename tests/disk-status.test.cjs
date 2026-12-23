const {test}=require('node:test');
const assert=require('node:assert/strict');
const vm=require('node:vm');
const fs=require('node:fs');
const path=require('node:path');
const source=fs.readFileSync(path.join(__dirname,'../core/static/disk-status.js'),'utf8');
function monitor() {
  const requests=[],handlers={},span={textContent:''},metric={dataset:{diskField:'free_gb'}},checked={};
  const banner={dataset:{diskUrl:'/api/v1/server/disk/'},hidden:true,querySelector:()=>span};
  let poll,stopped=false;
  const document={visibilityState:'visible',getElementById:()=>banner,
    querySelectorAll:selector=>selector==='[data-disk-field]'?[metric]:[checked],
    addEventListener(name,callback){handlers[name]=callback;}};
  vm.runInNewContext(source,{document,AbortController,Date,
    setInterval(callback){poll=callback;return 1;},clearInterval(){stopped=true;},
    setTimeout(){return 2;},clearTimeout(){},
    fetch(){return new Promise((resolve,reject)=>requests.push({resolve,reject}));}});
  return {requests,banner,span,metric,checked,poll,document,stopped:()=>stopped};
}
test('monitor updates warnings and clears them after recovery',async()=>{
  const p=monitor();
  let task=p.poll();
  p.requests[0].resolve({ok:true,status:200,json:async()=>({status:'critical',stale:false,message:'Low disk',
    free_gb:2.5,checked_at:'2026-11-18T00:00:00Z'})});
  await task;assert.equal(p.banner.hidden,false);assert.equal(p.span.textContent,'Low disk');
  assert.equal(p.banner.dataset.level,'critical');assert.match(p.metric.textContent,/2/);
  task=p.poll();
  p.requests[1].resolve({ok:true,status:200,json:async()=>({status:'ok',stale:false,message:'Recovered',
    free_gb:400,checked_at:'2026-11-18T00:01:00Z'})});
  await task;assert.equal(p.banner.hidden,true);
});
test('monitor does not report stale data as healthy or keep polling after logout',async()=>{
  const p=monitor();let task=p.poll();
  p.requests[0].resolve({ok:true,status:200,json:async()=>({status:'ok',stale:true,message:'Stale'})});
  await task;assert.equal(p.banner.hidden,false);
  task=p.poll();p.requests[1].resolve({status:403});
  await task;assert.equal(p.banner.hidden,true);assert.equal(p.stopped(),true);
  await p.poll();assert.equal(p.requests.length,2);
});
test('monitor reports network failure and skips background polls',async()=>{
  const p=monitor();p.document.visibilityState='hidden';await p.poll();assert.equal(p.requests.length,0);
  p.document.visibilityState='visible';const task=p.poll();p.requests[0].reject(new Error('offline'));
  await task;assert.equal(p.banner.hidden,false);assert.equal(p.banner.dataset.level,'unknown');
});
