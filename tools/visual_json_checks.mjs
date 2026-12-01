import assert from 'node:assert/strict';
import {decode} from '../web/visual-json.js';
const malformed='{"type":"bar","title":"Temperature (°C)", "x":["Lunedì", "Martedì", "Mercoledì", "Giovedì"], "series":[{"name":"Temp," "values":[18, 21, 17, 19]}]}';
assert.deepEqual(decode(malformed).value.series,[{name:'Temp,',values:[18,21,17,19]}]);
assert.equal(decode(malformed).recovered,true);
assert.equal(decode('{"name":"unchanged","value":[1,null,-3]}').recovered,false);
assert.deepEqual(decode('{"a":1,"b":[2,3,],}').value,{a:1,b:[2,3]});
assert.deepEqual(decode('{"text":"a \\\"word\\\"" "n":2}').value,{text:'a "word"',n:2});
for(const bad of ['{"x": [1 2]}','{"x": "unclosed}', '{"x":1','{"x":undefined}', '{"a" "b":2}', '{"x":}', '[1] [2]', '[1,,2]', '{"n":NaN}', '{"n":01}', '{"x": [1,2}'])assert.throws(()=>decode(bad),bad);
for(let i=0;i<2000;i++){
 const spec={n:i,values:[i,-i,null],name:'literal \\" {,} <script>'};
 const damaged=JSON.stringify(spec).replace(',"values"',' "values"');
 assert.deepEqual(decode(damaged).value,JSON.parse(JSON.stringify(spec)));
}
console.log('Visual JSON recovery passed: observed Bonsai missing comma, 2000 separator cases, trailing commas, exact values/strings, malformed/ambiguous input rejected');
