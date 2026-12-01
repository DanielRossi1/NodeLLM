// Recover separators/trailing commas, or one root-object end after a complete container. Never evaluate or invent values/quotes/inner delimiters.
export function decode(source){
 if(typeof source!=='string'||source.length>65536||new TextEncoder().encode(source).byteLength>65536)throw SyntaxError('Visual source exceeds 64 KiB');
 const pattern=/"(?:\\(?:["\\/bfnrt]|u[\da-fA-F]{4})|[^"\\\u0000-\u001f])*"|[{}\[\]:,]|true|false|null|-?(?:0|[1-9]\d*)(?:\.\d+)?(?:[eE][+-]?\d+)?/y;
 const tokens=[];let offset=0;
 while(offset<source.length){if(' \t\r\n'.includes(source[offset])){offset++;continue;}pattern.lastIndex=offset;const token=pattern.exec(source);if(!token)throw SyntaxError('Invalid visual JSON');tokens.push(token[0]);offset=pattern.lastIndex;}
 const stack=[],out=[];let complete=false,changes=0;
 const valueDone=()=>{if(stack.length)stack.at(-1).state='comma';else complete=true;};
 for(let i=0;i<tokens.length;i++){
  if(changes>128)throw SyntaxError('Too many visual corrections');
  const token=tokens[i],top=stack.at(-1),isKey=token.startsWith('"')&&tokens[i+1]===':';
  if(top?.state==='comma'&&top.type==='{'&&isKey){out.push(',');top.state='key';changes++;}
  if(token==='}'||token===']'){
   if(!top||top.type!==(token==='}'?'{':'['))throw SyntaxError('Unbalanced visual JSON');
   if(out.at(-1)===','){out.pop();changes++;}
   else if(top.state!=='comma'&&!(top.state==='key'&&top.type==='{')&&!(top.state==='value'&&top.type==='['))throw SyntaxError('Incomplete visual JSON');
   stack.pop();out.push(token);valueDone();continue;
  }
  if(token===','){if(!top||top.state!=='comma')throw SyntaxError('Invalid visual separator');top.state=top.type==='{'?'key':'value';out.push(token);continue;}
  if(token===':'){if(!top||top.state!=='colon')throw SyntaxError('Invalid visual key');top.state='value';out.push(token);continue;}
  if(top?.state==='key'){if(!isKey)throw SyntaxError('Visual keys need quotes');top.state='colon';out.push(token);continue;}
  if((top&&top.state!=='value')||(!top&&complete))throw SyntaxError('Invalid visual value');
  out.push(token);
  if(token==='{'||token==='['){if(stack.length>=16)throw SyntaxError('Visual JSON is too deeply nested');stack.push({type:token,state:token==='{'?'key':'value'});}
  else valueDone();
  if(changes>128)throw SyntaxError('Too many visual corrections');
 }
 // A single missing root end is unambiguous only after a complete container, with no other repair.
 if(changes===0&&stack.length===1&&stack[0].type==='{'&&stack[0].state==='comma'&&['}',']'].includes(out.at(-1)))return {value:JSON.parse(source+'}'),recovered:true};
 if(stack.length||!complete||changes>128)throw SyntaxError('Incomplete visual JSON');
 return {value:JSON.parse(changes?out.join(''):source),recovered:changes>0};
}
export function originalSource(figure,source,kind){
 const details=document.createElement('details'),summary=document.createElement('summary'),code=document.createElement('pre');
 details.className='chart-data';summary.textContent=kind+' formatting recovered · original source';code.textContent=source;
 details.append(summary,code);figure.append(details);
}
