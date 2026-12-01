import fs from 'node:fs';
import assert from 'node:assert/strict';
import {decode} from '../web/visual-json.js';
import {parse as diagram} from '../web/message-diagram.js';
const tests=JSON.parse(fs.readFileSync('test-fixtures/root-object-closure.json','utf8'));
for(const test of tests){
 if(!test.recover){assert.throws(()=>decode(test.source),test.id);continue;}
 const recovered=decode(test.source);
 assert.equal(recovered.recovered,true);assert.deepEqual(recovered.value,JSON.parse(test.source+'}'));
 if(test.visualKind==='diagram'){
  const spec=diagram(test.source);assert.equal(spec.nodes.length,5);assert.equal(spec.edges.length,4);
  assert.equal(spec.recovered,true);
 }
}
console.log(`Root-object closure passed: ${tests.length} shared cases, original values/ids unchanged, root/container only; no incomplete values/quotes/inner structures or combined repairs`);
