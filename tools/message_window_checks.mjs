import assert from 'node:assert/strict';
import {prefixHeights,locate,visibleIndices,estimatedHeight} from '../web/message-window.js';
const messages=Array.from({length:2048},(_,index)=>({type:'user',text:`Message ${index}`}));
const positions=prefixHeights(messages,(_,index)=>100); // Real measured heights can differ by message.
assert.equal(positions.length,2049);assert.equal(positions.at(-1),204800);
assert.equal(locate(positions,0),0);assert.equal(locate(positions,12340),123);assert.equal(locate(positions,999999),2047);
const first=visibleIndices(positions,0,600),middle=visibleIndices(positions,123400,600),last=visibleIndices(positions,204200,600);
assert.ok(first.includes(0) && last.includes(2047));assert.ok(middle.includes(1234) && !middle.includes(0));
assert.ok([first,middle,last].every(indices=>indices.length<=64));
assert.ok(visibleIndices(positions,123400,600,0).includes(0),'Offscreen focused row is retained');
assert.ok(visibleIndices(positions,0,999999,2047).length<=65);
assert.deepEqual(visibleIndices([0],0,600),[]);
const varied=prefixHeights(messages,message=>estimatedHeight({...message,text:'x'.repeat(Number(message.text.split(' ')[1])%17*100)},390,22));
for(let i=0;i<2048;i+=17){const rows=visibleIndices(varied,varied[i],600);assert.ok(rows.includes(i) && rows.length<=64);}
assert.ok(estimatedHeight({text:'line\n'.repeat(50000)},390,22)<=8022);
console.log('Message window checks passed: 2048 records, exact measured offsets, variable estimates, bounded viewport, focused row and both ends');
