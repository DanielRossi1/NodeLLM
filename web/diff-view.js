import {compact} from './diff-lines.js';
// Renders diff ops as literal text rows: "+" and "-" rows are coloured, unchanged runs collapse to a gap.
// "Show all lines" reveals every unchanged row; the toggle is absent when nothing is unchanged.
const element=(tag,text,className)=>{const node=document.createElement(tag);if(text!=null)node.textContent=text;if(className)node.className=className;return node;};
const prefix={add:'+ ',del:'- ',eq:'  ',hunk:''};
export function counts(ops){return {added:ops.filter(op=>op.type==='add').length,removed:ops.filter(op=>op.type==='del').length};}
export function renderDiff(ops,{context=3}={}){
  const view=element('div',null,'diff-view');
  const {added,removed}=counts(ops);
  view.append(element('p',`${added} added, ${removed} removed`,'diff-stats'));
  if(!added&&!removed){view.append(element('p','No text changes.','tool-consent'));return view;}
  const body=element('div',null,'diff-body');
  const hasUnchanged=ops.some(op=>op.type==='eq');
  const toggle=element('button','Show all lines','secondary diff-toggle');toggle.type='button';toggle.hidden=!hasUnchanged;
  let all=false;
  const paint=()=>{
    body.replaceChildren();
    const segments=all?[{type:'lines',ops}]:compact(ops,context);
    for(const segment of segments){
      if(segment.type==='gap'){body.append(element('div',`… ${segment.count} unchanged ${segment.count===1?'line':'lines'}`,'diff-gap'));continue;}
      for(const op of segment.ops)body.append(element('div',prefix[op.type]+op.text,`diff-line diff-${op.type}`));
    }
    toggle.textContent=all?'Show changes only':'Show all lines';
  };
  toggle.onclick=()=>{all=!all;paint();};
  paint();view.append(body,toggle);
  return view;
}
