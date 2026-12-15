const fs=require('fs'),vm=require('vm'),assert=require('node:assert/strict'),{test}=require('node:test'),path=require('path');
const source=fs.readFileSync(path.join(__dirname,'../../src/scheduler-web/app.js'),'utf8');
test('the export logo is optional on image errors and timeouts, and retries on the next export',async()=>{
 const images=[];let timer;
 const context=vm.createContext({
  Image:class {constructor(){images.push(this)}},
  setTimeout(callback){timer=callback;return 1},
  clearTimeout(){timer=null}
 });
 vm.runInContext(source.slice(0,source.indexOf('function scheduleImage')),context);
 const load=()=>vm.runInContext('exportLogo()',context);
 const missing=load();
 assert.equal(images[0].src,'/scheduler/logo.png');
 images[0].onerror();
 assert.equal(await missing,null);
 const stalled=load();
 timer();
 assert.equal(await stalled,null);
 assert.equal(images[1].onload,null);
 const retry=load();
 images[2].onload();
 assert.equal(await retry,images[2]);
 assert.equal(load(),retry);
});
function render(mode,start,end,days,holidays=[]) {
 const text=[],rects=[];const ctx={font:'',measureText(s){return {width:String(s).length*(parseInt(this.font.match(/(\d+)px/)?.[1]||'24')*.52)}},fillText(s,x,y){text.push({text:String(s),x,y})},fillRect(x,y,w,h){rects.push({x,y,w,h})},drawImage(){}};
 const canvas={getContext:()=>ctx};const context=vm.createContext({document:{createElement:()=>canvas},console});
 vm.runInContext(source.slice(0,source.indexOf('let exportedImage=null;'))+`function copy(d){return new Date(d.getFullYear(),d.getMonth(),d.getDate(),12)}function add(d,n){const x=copy(d);x.setDate(x.getDate()+n);return x}function iso(d){return d.getFullYear()+'-'+String(d.getMonth()+1).padStart(2,'0')+'-'+String(d.getDate()).padStart(2,'0')}`,context);
 context.snapshot={days,holidays};context.selection={mode,start:new Date(start+'T12:00:00'),end:new Date(end+'T12:00:00'),store:'Main Store'};
 vm.runInContext('scheduleImage(snapshot,selection,null)',context);
 for(const t of text){assert.ok(t.y>=0&&t.y<canvas.height,'Text outside page: '+t.text);assert.ok(t.x>=0&&t.x<canvas.width)}
 return {text:text.map(t=>t.text).join('\n'),canvas,rects};
}
const assignment={userId:42,displayName:'Alicia',shiftStartTime:'08:30',shiftEndTime:'16:30',lunchStartTime:'12:15'};
test('marks the employee at Rosehall in both Skeldon export layouts',()=>{
 const days=[{date:'2026-11-16',assignments:[{...assignment,workingAtStore:'Rosehall'}]}];
 for(const mode of ['week','semi']){
  const result=render(mode,'2026-11-16','2026-11-22',days);
  assert.match(result.text,/Alicia/);
  assert.match(result.text,/Working at\s+Rosehall/);
  assert.doesNotMatch(result.text,/8:30 AM|Lunch 12:15 PM/);
 }
});
test('defaults the assignment to Rosehall and submits only the selected day',async()=>{
 const date='2026-11-16',userId=42,request=[];
 let dialog;
 const context=vm.createContext({
  state:{
   locations:[{locationId:1,name:'Skeldon'},{locationId:2,name:'Other Store'},{locationId:3,name:'Rose Hall'}],
   snapshot:{scope:{locationId:1},days:[{date,assignments:[assignment]}]}
  },
  esc:String,
  $:selector=>selector==='#destinationStore'?{value:'3'}:{hidden:true},
  openDialog:(title,html,save)=>{dialog={title,html,save}},
  mutate:async(action,payload)=>request.push([action,JSON.stringify(payload)])
 });
 vm.runInContext(source.slice(source.indexOf('function assignStoreDialog'),source.indexOf('function removeAssignment')),context);
 vm.runInContext(`assignStoreDialog('${date}',${userId})`,context);
 assert.equal(dialog.title,'Assign to other store');
 assert.match(dialog.html,/<option value="3" selected>Rose Hall/);
 assert.doesNotMatch(dialog.html,/<option value="1"/);
 await dialog.save();
 assert.deepEqual(request,[['ASSIGN_TO_STORE',JSON.stringify({locationId:1,destinationLocationId:3,userId,date})]]);
});
test('exports the saved end time of a shortened lunch', () => {
 const shortened = {...assignment, lunchStartTime:'15:00', lunchDurationMinutes:30};
 const result = render('week','2026-11-16','2026-11-22',[{date:'2026-11-16',assignments:[shortened]}]);
 assert.match(result.text, /Lunch 3 PM.*3:30 PM/s);
 assert.doesNotMatch(result.text, /3:45 PM/);
});
test('weekly rows use only employees and dates in authorized loaded period',()=>{
 const result=render('week','2026-11-23','2026-11-29',[{date:'2026-11-23',assignments:[assignment]},{date:'2026-11-29',assignments:[{...assignment,shiftStartTime:'09:00'}]},{date:'2026-11-30',assignments:[{...assignment,displayName:'Outside period'}]}]);
 assert.equal((result.text.match(/Alicia/g)||[]).length,1);assert.match(result.text,/8:30 AM/);assert.match(result.text,/9 AM/);assert.match(result.text,/Lunch 12:15 PM/);assert.match(result.text,/OFF/);assert.doesNotMatch(result.text,/Outside period|Closed/);
});
test('semi-monthly includes every day of a 16 day half-month and manual holiday assignments',()=>{
 const result=render('semi','2026-12-16','2026-12-31',[{date:'2026-12-31',assignments:[assignment]}],[{holidayDate:'2026-12-31',name:'Special hours'}]);
 for(let day=16;day<=31;day++)assert.match(result.text,new RegExp(day+' Dec'));
 assert.match(result.text,/Special hours/);assert.match(result.text,/Alicia/);assert.doesNotMatch(result.text,/1 Jan/);
});
test('empty schedules and long employee names stay within image bounds',()=>{
 assert.match(render('week','2026-11-23','2026-11-29',[]).text,/No employees scheduled/);
 const name='Employee '.repeat(20),result=render('semi','2026-11-16','2026-11-30',[{date:'2026-11-16',assignments:[{...assignment,displayName:name,lunchStartTime:null}]}]);
 assert.match(result.text,/Lunch not set/);assert.ok(result.canvas.height>800);
});
