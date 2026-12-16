// Bounded presentation only: archive/context/copy retain original TeX; no external resources or shared macros.
export const inlineSource=String.raw`(?:\\\([^\n\`]{0,1024}?\\\)|(?<!\\)\$\$[^\n\`$]{1,4096}?\$\$|(?<![\\$])\$(?![\s$])[^\n$\`]{1,4096}?(?<![\s\\])\$(?![\d$]))`;
export const budget=()=>({characters:16384,formulas:32});
export const isToken=token=>token.startsWith('\\(')||token.startsWith('$');
export function block(lines,start) {
 const line=lines[start].trim(),opening=line.startsWith('$$')?'$$':line.startsWith('\\[')?'\\[':null;
 if(!opening)return null;const closing=opening==='$$'?'$$':'\\]';let token=line;
 for(let end=start;end<Math.min(lines.length,start+128);end++){
  if(end>start)token+='\n'+lines[end];
  const at=token.indexOf(closing,2);
  if(at>=2)return token.slice(at+2).trim()?null:{token:token.slice(0,at+2),next:end+1};
  if(token.length>8192)break;
 }
 return null; // Keep incomplete streaming delimiters literal until the closing token arrives.
}
export function draw(root,token,state,display=false) {
 const doubled=token.startsWith('$$')||token.startsWith('\\['),width=doubled||token.startsWith('\\(')?2:1;
 const source=token.slice(width,-width),element=document.createElement('span');
 const usable=source.length<=4096&&state.characters>=source.length&&state.formulas>0&&globalThis.katex?.render;
 element.className=doubled||display?'math-expression math-display':'math-expression';
 if(usable){
  state.characters-=source.length;state.formulas--;
  try{globalThis.katex.render(source,element,{displayMode:doubled||display,output:'htmlAndMathml',throwOnError:true,trust:false,strict:'error',maxSize:8,maxExpand:200,macros:{}});root.append(element);return;}
  catch{} // Errors can contain model text: never place them into HTML or diagnostics.
 }
 element.className+=' math-fallback';element.textContent=token;element.title='Formula could not be displayed: the original LaTeX text is kept.';root.append(element);
}
