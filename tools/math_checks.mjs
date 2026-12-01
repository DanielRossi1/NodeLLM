import assert from 'node:assert/strict';
import fs from 'node:fs';
import vm from 'node:vm';
import {render} from '../web/message-markdown.js';
import {inlineSource,block,budget,draw} from '../web/message-math.js';
class Node {
 constructor(tag='text',value=''){this.tag=tag;this.value=value;this.children=[];this.dataset={};this.style={};this.attrs={};}
 set textContent(text){this.value=String(text);this.children=[];}get textContent(){return this.value+this.children.map(child=>child.textContent).join('');}
 append(...nodes){this.children.push(...nodes);}replaceChildren(){this.value='';this.children=[];}setAttribute(k,v){this.attrs[k]=v;}
 all(){return this.children.flatMap(child=>[child,...child.all()]);}
}
globalThis.document={createElement:tag=>new Node(tag),createTextNode:text=>new Node('text',text)};
const sandbox={};vm.runInNewContext(fs.readFileSync(new URL('../web/vendor/katex/katex.min.js',import.meta.url),'utf8'),sandbox);const actual=sandbox.katex,calls=[];
globalThis.katex={render(source,root,options){calls.push({source,options});const html=actual.renderToString(source,options);assert.ok(!/<(?:script|img|iframe)\b|href=|src=/.test(html));root.textContent=source;}};
const root=new Node('div');
render(root,String.raw`Test $x^2$ e \(\frac{1}{2}\).`);assert.deepEqual(calls.map(c=>c.source),['x^2',String.raw`\frac{1}{2}`]);
for(const call of calls){assert.equal(call.options.trust,false);assert.equal(call.options.maxExpand,200);assert.equal(call.options.maxSize,8);assert.deepEqual(call.options.macros,{});assert.equal(call.options.output,'htmlAndMathml');}
calls.length=0;render(root,String.raw`$$\begin{pmatrix}1 & 2 \\3 & 4\end{pmatrix}$$`);assert.equal(calls.length,1);assert.equal(calls[0].options.displayMode,true);
calls.length=0;render(root,String.raw`\[
a^2+b^2=c^2
\]`);assert.equal(calls.length,1);assert.ok(calls[0].source.includes('a^2'));
calls.length=0;render(root,'$5 and $6; `\\(x\\)` and `$x$`\n```latex\n$$x^2$$\n```');assert.equal(calls.length,0,'Currency and code remain literal');
render(root,'$$ unfinished\n$another unfinished');assert.equal(calls.length,0);assert.ok(root.textContent.includes('unfinished'));
render(root,String.raw`<img src=x onerror=alert(1)> $\href{javascript:alert(1)}{x}$ $\includegraphics{https://example.com/pixel}$`);assert.equal(root.all().filter(n=>['img','a','script'].includes(n.tag)).length,0);
render(root,String.raw`$\unknown{<script>alert(1)</script>}$`);assert.ok(root.all().some(n=>n.className?.includes('math-fallback')));assert.ok(root.textContent.includes('<script>'));
calls.length=0;draw(root,'$'+'x'.repeat(4097)+'$',budget());assert.equal(calls.length,0);
render(root,Array(40).fill('$x$').join(' '));assert.equal(calls.length,32,'Formula count is bounded per message');
calls.length=0;render(root,Array(6).fill('$'+'x'.repeat(4000)+'$').join(' '));assert.equal(calls.length,4,'Total formula text is bounded across the message');
render(root,String.raw`$\def\loop{\loop}\loop$`);assert.ok(root.all().some(n=>n.className?.includes('math-fallback')),'Macro loops fall back without hanging');
render(root,String.raw`$\gdef\owned{7}x$ $\owned$`);assert.ok(root.all().some(n=>n.className?.includes('math-fallback')),'Macros never persist across expressions');
assert.equal(block(['$$','x','$$ tail'],0),null);assert.equal(block(['\\[','x','\\]'],0).next,3);
console.log('Math checks PASS: real KaTeX parsing, four delimiters/matrix, code/currency/stream literals, trust=false/HTML/resource rejection, macro isolation/limits and plain-text fallback');
