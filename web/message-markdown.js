// Deliberately bounded Markdown subset. Model text is never assigned to innerHTML.
import {link as safeLink} from './message-link.js';
import {table,list} from './message-blocks.js';
import * as math from './message-math.js';
import {draw as chart} from './message-chart.js';
import {draw as diagram} from './message-diagram.js';
import {renderHtmlPreview} from './html-preview.js';
import {portableHtml} from './html-preview-policy.js';
import {visualMenu,htmlMenu} from './message-export.js';
import {append as codeBlock} from './message-code.js';
const node = (tag,text) => { const value = document.createElement(tag); if (text != null) value.textContent = text; return value; };
function inline(root,text,depth=0,state=math.budget()) {
  if (depth > 4) { root.append(document.createTextNode(text)); return; }
  // Spans are bounded: an unclosed marker otherwise scans to the end of the line from every start (quadratic on long lines).
  // A link destination may hold one balanced pair of parentheses (Wikipedia-style 'Foo_(bar)'). Italic may contain bold.
  const ordinary = /(`[^`\n]{1,16384}`|\*\*[^\n]{1,16384}?\*\*(?!\*)|~~[^\n]{1,16384}?~~|\*(?![\s*])(?:[^*\n]|\*\*[^*\n]{1,16384}?\*\*){1,16384}?(?<!\s)\*|(?<!\w)_(?!\s)[^_\n]{1,16384}?(?<!\s)_(?!\w)|\[[^\]\n]{1,2048}\]\(https?:\/\/(?:[^()\s]|\([^()\s]*\)){1,2048}\))/g;
  const pattern=new RegExp(`${math.inlineSource}|${ordinary.source}`,'g');
  let cursor = 0, count = 0;
  for (const match of text.matchAll(pattern)) {
    if (++count > 512) break;
    root.append(document.createTextNode(text.slice(cursor,match.index))); const token = match[0];
    if(math.isToken(token))math.draw(root,token,state);
    else if (token.startsWith('`')) root.append(node('code',token.slice(1,-1)));
    else if (token.startsWith('**') || token.startsWith('~~') || token.startsWith('*') || token.startsWith('_')) {
      const width = token.startsWith('**') || token.startsWith('~~') ? 2 : 1;
      const element = node(token.startsWith('**') ? 'strong' : token.startsWith('~~') ? 'del' : 'em');
      inline(element,token.slice(width,-width),depth+1,state); root.append(element);
    }
    else {
      const split = token.indexOf(']('), title = token.slice(1,split), address = token.slice(split+2,-1);
      const link=safeLink(title,address);root.append(link||document.createTextNode(token));
    }
    cursor = match.index + token.length;
  }
  root.append(document.createTextNode(text.slice(cursor)));
}
export function render(root,text,depth=0,state=math.budget()) {
  if (depth > 8) { root.textContent = text; return; }
  const decorate=(target,value)=>inline(target,value,0,state);
  root.replaceChildren(); const lines = text.slice(0,128000).split('\n'); let index = 0, blocks = 0;
  while (index < lines.length && blocks++ < 512) {
    const line = lines[index];
    if (!line.trim()) { index++; continue; }
    const fence = /^\s*(`{3,}|~{3,})\s*([^`\s~]{0,64})(?:[ \t]+json)?\s*$/i.exec(line);
    if (fence) {
      const end=new RegExp('^\\s*'+fence[1][0]+'{'+fence[1].length+',}\\s*$'),language=fence[2].toLowerCase();
      const codeLines = []; index++; while (index < lines.length && !end.test(lines[index])) codeLines.push(lines[index++]);
      const complete=index<lines.length;if(complete)index++;
      // Drawings stay live SVG; a file (PNG, SVG or source) is built only when the user chooses Save or Share. Invalid or still streaming: shown as code.
      // A json fence is drawn only when its content is a valid chart or diagram; otherwise it stays code.
      const source = codeLines.join('\n');
      const figure = complete && (language === 'chart' ? chart(root, source) : language === 'diagram' ? diagram(root, source)
        : language === 'json' ? (chart(root, source) || diagram(root, source)) : false);
      if (figure) { figure.append(visualMenu(figure, source)); continue; }
      if (complete && language === 'html') { const preview = renderHtmlPreview(codeLines.join('\n')); // isolated, runs only on request
        if (preview) { root.append(preview); preview.append(htmlMenu(preview, portableHtml(codeLines.join('\n')))); } }
      codeBlock(root, codeLines.join('\n'), language); continue;
    }
    const formula=math.block(lines,index);if(formula){math.draw(root,formula.token,state,true);index=formula.next;continue;}
    const heading = /^(#{1,4})\s+(.+)$/.exec(line);
    if (heading) { const title = node(`h${Math.min(heading[1].length+1,5)}`); decorate(title,heading[2]); root.append(title); index++; continue; }
    const tableEnd = table(root,lines,index,decorate);
    if (tableEnd != null) { index = tableEnd; continue; }
    const listEnd = list(root,lines,index,decorate);
    if (listEnd != null) { index = listEnd; continue; }
    if (/^\s*>\s?/.test(line)) {
      const content = []; while (index < lines.length && /^\s*>\s?/.test(lines[index])) content.push(lines[index++].replace(/^\s*>\s?/,''));
      const quote = node('blockquote'); render(quote,content.join('\n'),depth+1,state); root.append(quote); continue;
    }
    const paragraph = node('p'); decorate(paragraph,line); root.append(paragraph); index++;
  }
  if (index < lines.length) root.append(node('p',lines.slice(index).join('\n')));
  if (depth === 0 && text.length > 128000) root.append(node('p','Message truncated for display'));
}
