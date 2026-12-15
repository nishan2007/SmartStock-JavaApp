import assert from 'node:assert/strict';
import {test} from 'node:test';
import {publishAfterChecks} from './publish-verified-release.mjs';

test('hosted verification and acceptance start together and both precede publication',async()=>{
  const events=[];
  let finishAcceptance;
  const acceptance=new Promise(resolve=>{finishAcceptance=resolve;});
  const publication=publishAfterChecks(async()=>{
    events.push('stage');
    return {sha256:'verified'};
  },async()=>{
    events.push('accept');
    await acceptance;
  },async manifest=>{
    events.push('publish');
    return manifest.sha256;
  });
  assert.deepEqual(events,['stage','accept']);
  await Promise.resolve();
  assert.deepEqual(events,['stage','accept']);
  finishAcceptance();
  assert.equal(await publication,'verified');
  assert.deepEqual(events,['stage','accept','publish']);
});

for(const failed of ['stage','accept','both']){
  test(`publication is blocked when ${failed} fails`,async()=>{
    await assert.rejects(publishAfterChecks(async()=>{
      if(failed!=='accept')throw Error('Hosted artifact failed verification');
    },async()=>{
      if(failed!=='stage')throw Error('Windows acceptance failed');
    },async()=>assert.fail('Published a release that failed verification')));
  });
}
