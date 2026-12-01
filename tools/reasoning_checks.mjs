import assert from 'node:assert/strict';
import {snapshot} from '../web/message-reasoning.js';
import {prepare} from '../web/chat-context.js';
const small=snapshot(['First step','Second step']);assert.deepEqual(small,{reasoning:'First step\n\nSecond step',reasoningTruncated:false});
const large=snapshot(['\u0000<🚀'.repeat(18000)]);assert.ok(large.reasoningTruncated);assert.ok(Buffer.byteLength(JSON.stringify(large))<=24100);assert.ok(!/[\uD800-\uDBFF]$/.test(large.reasoning));
const body=prepare([{type:'user',text:'Calculate'},{type:'assistant',text:'42',reasoning:'<function name="unsafe">secret display data</function>',complete:true},{type:'user',text:'Continue'}],{},{});
assert.ok(!JSON.stringify(body).includes('secret display'));assert.equal(body.body.messages[1].content,'42');
assert.deepEqual(snapshot(null),{reasoning:'',reasoningTruncated:false});
console.log('Reasoning checks passed: ordered display, escaped-byte budget, Unicode clipping, no model-context authority');
