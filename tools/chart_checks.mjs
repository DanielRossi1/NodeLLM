// ```chart blocks: strict validation, safe SVG drawing, legend, readout, data table and code fallback.
import assert from 'node:assert/strict';
import { setGlobal } from './test_globals.mjs';
class Node {
  constructor(tag){this.tag=tag;this.children=[];this.attrs={};this.dataset={};this.listeners={};this.ownText='';}
  get classList(){return {contains:name=>(this.className||'').split(' ').includes(name)};}
  querySelector(selector){return this.find(selector)[0]??null;}
  set textContent(value){this.ownText=String(value);this.children=[];} get textContent(){return this.ownText+this.children.map(c=>c.textContent).join('');}
  append(...nodes){for(const node of nodes)this.children.push(typeof node==='string'?Object.assign(new Node('#text'),{ownText:node}):node);}
  replaceChildren(...nodes){this.children=[];this.append(...nodes);} setAttribute(k,v){this.attrs[k]=String(v);} getAttribute(k){return this.attrs[k];}
  addEventListener(type,fn){this.listeners[type]=fn;} all(){return this.children.flatMap(c=>[c,...c.all()]);}
  find(tag){return this.all().filter(n=>n.tag===tag);}
}
globalThis.document={createElement:tag=>new Node(tag),createElementNS:(_,tag)=>new Node(tag),createTextNode:text=>Object.assign(new Node('#text'),{ownText:String(text)})};
setGlobal('navigator', {clipboard:{writeText:async()=>{}}});
const {parse,draw}=await import('../web/message-chart.js'),{render}=await import('../web/message-markdown.js');
const bar={type:'bar',title:'Sales <b>by</b> quarter',x:['Q1','Q2','Q3'],series:[{name:'2025',values:[12,18,null]},{name:'2026',values:[15,-3,14]}],unit:'k€'};
assert.equal(parse(JSON.stringify({...bar,unit:'migliaia di euro'})).unit,'migliaia di euro','Explicit units must remain complete');
assert.equal(parse(JSON.stringify({...bar,unit:'a'.repeat(64)})).unit.length,64);
assert.throws(()=>parse(JSON.stringify({...bar,unit:'a'.repeat(65)})),/unit/i);
for(const [spec,reason] of [[{...bar,type:'radar'},/type/],[{...bar,x:[]},/labels/],[{...bar,series:[{name:'a',values:[1]}]},/one value per label/],
  [{...bar,series:[{name:'a',values:[1,'2',3]}]},/numbers/],[{...bar,type:'pie'},/pie/],[{...bar,series:Array(7).fill({name:'a',values:[1,2,3]})},/1 to 6/]])
  assert.throws(()=>parse(JSON.stringify(spec)),reason);
assert.throws(()=>parse('{"type":"bar",'),SyntaxError,'incomplete streaming JSON is not a chart yet');
const root=new Node('div');assert.ok(draw(root,JSON.stringify(bar)));
const figure=root.children[0];assert.equal(figure.find('figcaption')[0].textContent,'Sales <b>by</b> quarter','titles are literal text');
assert.equal(figure.find('rect').length,5,'one bar per non-null value');assert.ok(figure.find('rect').every(r=>Number(r.attrs.rx)<=4));
assert.ok(figure.find('line').some(l=>l.attrs.class==='chart-baseline'),'negative values keep a zero baseline');
assert.deepEqual(figure.find('li').map(li=>li.textContent),['2025','2026'],'two series get a legend');
const readout=figure.find('p')[0],mark=figure.find('rect')[1];mark.listeners.click();assert.equal(readout.textContent,'Q2, 2025: 18 k€','tap reads the value in text');
assert.equal(figure.find('tr').length,4);assert.ok(figure.find('td').some(td=>td.textContent==='no value'),'the table shows missing values');
const line=new Node('div');draw(line,JSON.stringify({type:'line',x:['Jan','Feb','Mar'],series:[{name:'Temp',values:[3,null,9]}]}));
const path=line.find('path')[0].attrs.d;assert.ok(path.startsWith('M')&&path.split('M').length===3,'a gap splits the line');assert.equal(line.find('ul').length,0,'one series needs no legend');
const pie=new Node('div');draw(pie,JSON.stringify({type:'pie',x:['A','B'],series:[{name:'Share',values:[3,1]}]}));
assert.equal(pie.find('path').length,2);pie.find('path')[0].listeners.focus();assert.ok(pie.find('p')[0].textContent.includes('(75%)'));
const markdown=new Node('div');render(markdown,'Results:\n```chart\n'+JSON.stringify(bar)+'\n```\nDone.');
assert.equal(markdown.find('figure').length,1,'chart fences render as charts');
const broken=new Node('div');render(broken,'```chart\n{"type":"bar",\n```');
assert.equal(broken.find('figure').length,0);assert.ok(broken.textContent.includes('"type":"bar"'),'invalid charts stay visible as code');
console.log('Chart checks passed: strict spec, literal text, bars/lines/pie, baseline, legend, tap readout, data table, code fallback');
// Axis ticks must include the largest point; tiny values must not be rounded to zero.
const upper=new Node('div');draw(upper,JSON.stringify({type:'bar',x:['A'],series:[{values:[7]}]}));
assert.ok(Number(upper.find('rect')[0].attrs.y)>=16,'the highest bar stays inside the plot');
const tiny=new Node('div');draw(tiny,JSON.stringify({type:'line',x:['A'],series:[{values:[1e-12]}]}));
assert.ok(tiny.find('td').some(cell=>cell.textContent.includes('E')||cell.textContent.includes('e')),'tiny values remain visible');
assert.ok(tiny.all().every(node=>Object.values(node.attrs).every(value=>!value.includes('NaN')&&!value.includes('Infinity'))));
for(const value of [1e308,1e-308])assert.throws(()=>parse(JSON.stringify({type:'bar',x:['A'],series:[{values:[value]}]})),/range/);
console.log('Chart numerical checks passed: enclosing axis, tiny scientific values and bounded finite coordinates');

const crowded=new Node('div');draw(crowded,JSON.stringify({type:'bar',x:Array.from({length:60},(_,i)=>String(i)),series:Array.from({length:6},(_,i)=>({name:String(i),values:Array(60).fill(i+1)}))}));
assert.ok(crowded.find('rect').every(n=>Number(n.attrs.x)>=52&&Number(n.attrs.x)+Number(n.attrs.width)<=624), 'Every bar of a supported 60-label/6-series chart must stay inside the plot');
const emptyPie=new Node('div');draw(emptyPie,JSON.stringify({type:'pie',x:['A','B'],series:[{values:[0,null]}]}));
assert.equal(emptyPie.find('path').length,0,'Zero/missing pie values must not fabricate slices');
assert.ok(emptyPie.textContent.includes('No positive values'),'An empty pie needs an explicit explanation');
console.log('Chart stress boundaries passed: dense bars and empty pies');
for(const [open,close] of [['~~~chart','~~~'],['````CHART','````'],['```chart json','```']]){
 const alternate=new Node('div');render(alternate,open+'\n'+JSON.stringify(bar)+'\n'+close);
 assert.equal(alternate.find('figure').length,1,'Standard fenced visual block: '+open);
}
const streaming=new Node('div');render(streaming,'```chart\n'+JSON.stringify(bar));
assert.equal(streaming.find('figure').length,0,'A visual block must be complete before it becomes an artifact');
// A model may write a valid chart as a json fence (follow-up turns carry no chart tool): it draws; invalid json stays code.
const jsonFence=new Node('div');render(jsonFence,'Ecco:\n```json\n'+JSON.stringify(bar)+'\n```');
assert.equal(jsonFence.find('figure').length,1,'a valid chart in a json fence renders as a chart');
const jsonBroken=new Node('div');render(jsonBroken,'```json\n{"type":"line","x":["A"],"series":[{"name":"n","values":[1,2]}]}\n```');
assert.equal(jsonBroken.find('figure').length,0,'a json fence that is not a valid chart stays code');
assert.ok(jsonBroken.textContent.includes('"values"'),'the invalid json remains visible');
const jsonNote=new Node('div');render(jsonNote,'```json\n{"name":"Ada","age":36}\n```');
assert.equal(jsonNote.find('figure').length,0,'ordinary json data is not drawn');
console.log('Visual fence checks passed: tildes, longer delimiters, case, json annotation and streaming boundary');
const alternateXY={type:'line',title:'Temperatura (°C)',x:['Lunedì','Martedì','Mercoledì','Giovedì'],y:[18,21,17,19],unit:'°C'};
const normalizedXY=parse(JSON.stringify(alternateXY));assert.deepEqual(normalizedXY.series[0].values,alternateXY.y);
const alternateRoot=new Node('div');draw(alternateRoot,JSON.stringify(alternateXY));assert.equal(alternateRoot.find('figure').length,1);assert.equal(alternateRoot.find('pre')[0].textContent,JSON.stringify(alternateXY),'Original alternate schema preserved');
assert.deepEqual(parse(JSON.stringify({type:'bar',labels:['A','B'],datasets:[{label:'Counts',data:[2,3]}]})).series,[{name:'Counts',values:[2,3]}]);

// Full semantic text survives beyond the preview and remains distinguishable after a shared prefix.
const longPrefix='Identical prefix '.repeat(12),names=[longPrefix+'A',longPrefix+'B'];
const longSpec={type:'bar',title:longPrefix+'Title',x:names,series:[{name:longPrefix+'Series',values:[4,8]}],unit:'kg'};
const preserved=parse(JSON.stringify(longSpec));assert.deepEqual(preserved.x,names);assert.equal(preserved.title,longSpec.title);assert.equal(preserved.series[0].name,longSpec.series[0].name);
const longRoot=new Node('div');draw(longRoot,JSON.stringify(longSpec));
assert.ok(longRoot.find('td').some(n=>n.textContent===names[0]));assert.ok(longRoot.find('td').some(n=>n.textContent===names[1]));
assert.ok(longRoot.find('th').some(n=>n.textContent===longSpec.series[0].name));
longRoot.find('rect')[1].listeners.click();assert.ok(longRoot.find('p')[0].textContent.includes(names[1]));
assert.ok(longRoot.find('text').some(n=>n.attrs['aria-label']===names[0]),'full axis label is accessible');
console.log('Chart text integrity passed: full labels/title/series/table/tooltip after long common prefixes');
