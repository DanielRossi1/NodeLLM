const node = tag => document.createElement(tag);
// Escaped pipes and inline-code pipes stay in their cell. HTML remains literal text.
function cells(line) {
  if (!line.includes('|')) return null;
  const result = []; let text = '',code = false;
  for (let i=0;i<line.length;i++) {
    if (line[i]==='\\' && line[i+1]==='|') { text+='|'; i++; }
    else if (line[i]==='`') { code=!code; text+=line[i]; }
    else if (line[i]==='|' && !code) { result.push(text.trim()); text=''; }
    else text+=line[i];
  }
  result.push(text.trim());
  if (line.trim().startsWith('|')) result.shift();
  if (line.trim().endsWith('|') && result.at(-1)==='') result.pop();
  return result.length<=24 ? result : null;
}
export function table(root,lines,index,inline) {
  const header = cells(lines[index]), rules = cells(lines[index+1] || '');
  if (!header || !rules || header.length!==rules.length || !rules.every(cell=>/^(?::-+:|:-+|-+:|-{3,})$/.test(cell))) return null;
  const wrapper=node('div'), body=node('table'), head=node('thead'), rows=node('tbody');
  wrapper.className='markdown-table'; wrapper.tabIndex=0; wrapper.setAttribute('role','region'); wrapper.setAttribute('aria-label','Table, scroll to read all columns');
  const addRow = (values,parent,tag) => {
    const row=node('tr'); values.forEach((value,column)=>{
      const cell=node(tag); const rule=rules[column];
      if (tag==='th') cell.setAttribute('scope','col');
      cell.style.textAlign=rule.startsWith(':') && rule.endsWith(':') ? 'center' : rule.endsWith(':') ? 'right' : 'left';
      inline(cell,value); row.append(cell);
    }); parent.append(row);
  };
  addRow(header,head,'th'); index+=2;
  for (let count=0;index<lines.length && count<128;count++,index++) {
    const values=cells(lines[index]); if (!values || values.length!==header.length) break;
    addRow(values,rows,'td');
  }
  body.append(head,rows); wrapper.append(body); root.append(wrapper); return index;
}
const marker = line => /^( {0,32})([-*+] |\d+[.)] )(.+)$/.exec(line);
// A wrapped line without a marker continues the item above it (CommonMark lazy continuation), unless it starts another block.
const continues = (line, item) => !!item && line.trim() !== '' && !/^\s*(`{3,}|~{3,}|#{1,4}\s|>)/.test(line);
export function list(root,lines,index,inline) {
  if (!marker(lines[index])) return null;
  const stack=[];
  for (let count=0;index<lines.length && count<512;count++,index++) {
    const match=marker(lines[index]);
    if (!match) {
      const item=stack.at(-1)?.item; if (!continues(lines[index],item)) break;
      item.append(document.createTextNode(' ')); inline(item,lines[index].trim()); continue;
    }
    const indent=match[1].length, ordered=/^\d/.test(match[2]);
    while (stack.length && indent<stack.at(-1).indent) stack.pop();
    if (stack.length && indent===stack.at(-1).indent && ordered!==stack.at(-1).ordered) stack.pop();
    if (!stack.length || indent>stack.at(-1).indent) {
      const element=node(ordered ? 'ol' : 'ul');
      if (ordered) element.start=Number.parseInt(match[2],10);
      (stack.at(-1)?.item || root).append(element); stack.push({indent,ordered,element,item:null});
    }
    const current=stack.at(-1), item=node('li'); inline(item,match[3]); current.element.append(item); current.item=item;
  }
  return index;
}
