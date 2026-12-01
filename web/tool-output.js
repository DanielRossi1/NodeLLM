// Tool output as literal text. Long output shows its first part; "Show more" reveals the rest, which the snapshot already bounds.
const element=(tag,text,className)=>{const node=document.createElement(tag);if(text!=null)node.textContent=text;if(className)node.className=className;return node;};
export const head=(text,limit=1200)=>text.length<=limit?text:text.slice(0,limit).replace(/[\uD800-\uDBFF]$/,'');
export function section(label,text,{limit=1200,className}={}){
  const wrap=element('div',null,'tool-output');wrap.append(element('h4',label));
  const pre=element('pre',head(text,limit),className);wrap.append(pre);
  if(text.length<=limit)return wrap;
  const more=element('button','Show more','secondary tool-more');more.type='button';let full=false;
  more.onclick=()=>{full=!full;pre.textContent=full?text:head(text,limit);more.textContent=full?'Show less':'Show more';};
  wrap.append(more);return wrap;
}
