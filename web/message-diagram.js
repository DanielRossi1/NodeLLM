// Diagrams from a ```diagram JSON block (flows, architectures, steps): layered layout drawn with DOM/SVG methods only.
import {decode,originalSource} from './visual-json.js';
import {identifier} from './visual-id.js';
import {shorten,wrapLabel} from './visual-text.js';
const SVG='http://www.w3.org/2000/svg',NODE_W=150,NODE_H=48,GAP_X=46,GAP_Y=54,PAD=16;
let markerSequence=0;
const svg=(tag,attributes={})=>{const node=document.createElementNS(SVG,tag);for(const [key,value] of Object.entries(attributes))node.setAttribute(key,String(value));return node;};
const html=(tag,text,className)=>{const node=document.createElement(tag);if(text!=null)node.textContent=text;if(className)node.className=className;return node;};

/** Validates a diagram spec; throws a reason when it is not drawable. */
export function parse(source){
  const decoded=decode(source),spec=decoded.value;
  if(!spec||!Array.isArray(spec.nodes)||!spec.nodes.length||spec.nodes.length>40)throw Error('nodes needs 1 to 40 entries');
  const nodes=spec.nodes.map(node=>({id:identifier(node?.id),label:String(node?.label??node?.id??''),shape:['box','round','diamond'].includes(node?.shape)?node.shape:'box'}));
  const ids=new Set(nodes.map(node=>node.id));if(ids.size!==nodes.length||ids.has(''))throw Error('every node needs a unique id');
  if(spec.edges!=null&&(!Array.isArray(spec.edges)||spec.edges.length>80))throw Error('edges needs an array of at most 80 entries');
  const edges=(spec.edges??[]).map(edge=>({from:identifier(edge?.from),to:identifier(edge?.to),label:String(edge?.label??'')}));
  if(edges.some(edge=>!ids.has(edge.from)||!ids.has(edge.to)))throw Error('edges must connect existing node ids');
  return {title:String(spec.title??''),direction:spec.direction==='LR'?'LR':'TB',nodes,edges,recovered:decoded.recovered};
}
/** Longest-path layers over a DAG: a depth-first visit from the sources marks back edges of cycles, which are ignored. */
function layers(spec){
  const back=new Set(),state=new Map(),incoming=new Set(spec.edges.map(edge=>edge.to));
  const visit=id=>{state.set(id,1);spec.edges.forEach((edge,i)=>{if(edge.from!==id)return;const seen=state.get(edge.to);if(seen===1)back.add(i);else if(!seen)visit(edge.to);});state.set(id,2);};
  [...spec.nodes.filter(node=>!incoming.has(node.id)),...spec.nodes].forEach(node=>{if(!state.has(node.id))visit(node.id);});
  const level=new Map(spec.nodes.map(node=>[node.id,0]));
  for(let pass=0;pass<spec.nodes.length;pass++)spec.edges.forEach((edge,i)=>{const next=level.get(edge.from)+1;if(!back.has(i)&&next>level.get(edge.to))level.set(edge.to,next);});
  return level;
}

/** Draws a diagram into [root]; returns the figure, or false (drawing nothing) when the block is not a valid diagram. */
export function draw(root,source){
  let spec;try{spec=parse(source);}catch{return false;}
  const level=layers(spec),rows=new Map();spec.nodes.forEach(node=>{const l=level.get(node.id);rows.set(l,[...(rows.get(l)||[]),node]);});
  const across=Math.max(...[...rows.values()].map(row=>row.length)),depth=Math.max(...rows.keys())+1,horizontal=spec.direction==='LR';
  const spanW=(horizontal?depth:across)*(NODE_W+GAP_X)-GAP_X+PAD*2,spanH=(horizontal?across:depth)*(NODE_H+GAP_Y)-GAP_Y+PAD*2,at=new Map();
  for(const [l,row] of rows)row.forEach((node,i)=>{const offset=(across-row.length)/2+i;
    at.set(node.id,horizontal?[PAD+l*(NODE_W+GAP_X),PAD+offset*(NODE_H+GAP_Y)]:[PAD+offset*(NODE_W+GAP_X),PAD+l*(NODE_H+GAP_Y)]);});
  const plot=svg('svg',{viewBox:`0 0 ${spanW} ${spanH}`,role:'img','aria-label':spec.title||'Diagram',class:'diagram-plot'});
  const markerId=`diagram-arrow-${++markerSequence}`;
  const defs=svg('defs'),marker=svg('marker',{id:markerId,viewBox:'0 0 10 10',refX:9,refY:5,markerWidth:7,markerHeight:7,orient:'auto-start-reverse'});
  marker.append(svg('path',{d:'M0,0L10,5L0,10Z',class:'diagram-arrowhead'}));defs.append(marker);plot.append(defs);
  for(const edge of spec.edges){
    const [ax,ay]=at.get(edge.from),[bx,by]=at.get(edge.to),sx=ax+NODE_W/2,sy=ay+NODE_H/2,tx=bx+NODE_W/2,ty=by+NODE_H/2;
    const exit=horizontal?[ax+NODE_W,sy]:[sx,ay+NODE_H],enter=horizontal?[bx,ty]:[tx,by],back=horizontal?bx<=ax:by<=ay;
    const [x1,y1]=back?[sx,sy]:exit,[x2,y2]=back?[tx,ty]:enter;
    plot.append(svg('path',{d:`M${x1},${y1}L${x2},${y2}`,class:'diagram-edge','marker-end':`url(#${markerId})`}));
    if(edge.label){const label=svg('text',{x:(x1+x2)/2+6,y:(y1+y2)/2-4,class:'diagram-edge-label'});label.textContent=shorten(edge.label,30);label.setAttribute('aria-label',edge.label);const title=svg('title');title.textContent=edge.label;label.append(title);plot.append(label);}
  }
  let textSequence=0;
  for(const node of spec.nodes){
    const [x,y]=at.get(node.id),group=svg('g',{class:`diagram-node diagram-${node.shape}`,role:'img','aria-label':node.label});
    group.append(node.shape==='diamond'?svg('path',{d:`M${x+NODE_W/2},${y}L${x+NODE_W},${y+NODE_H/2}L${x+NODE_W/2},${y+NODE_H}L${x},${y+NODE_H/2}Z`}):
      svg('rect',{x,y,width:NODE_W,height:NODE_H,rx:node.shape==='round'?NODE_H/2:8}));
    const clipId=`${markerId}-text-${++textSequence}`,clip=svg('clipPath',{id:clipId});clip.append(svg('rect',{x:x+5,y:y+5,width:NODE_W-10,height:NODE_H-10}));defs.append(clip);
    const description=svg('title');description.textContent=node.label;group.append(description);
    const lines=wrapLabel(node.label);lines.forEach((line,i)=>{const text=svg('text',{x:x+NODE_W/2,y:y+NODE_H/2+(i-(lines.length-1)/2)*15+5,'text-anchor':'middle','aria-hidden':'true','clip-path':`url(#${clipId})`});text.textContent=line;group.append(text);});
    plot.append(group);
  }
  const figure=html('figure',null,'diagram');if(spec.title)figure.append(html('figcaption',spec.title,'chart-title'));
  const text=html('details',null,'chart-data'),list=html('ul');text.append(html('summary','Diagram as text'));
  const names=new Map(spec.nodes.map(node=>[node.id,node.label]));
  for(const edge of spec.edges)list.append(html('li',`${names.get(edge.from)} → ${names.get(edge.to)}${edge.label?` (${edge.label})`:''}`));
  spec.nodes.filter(node=>!spec.edges.some(edge=>edge.from===node.id||edge.to===node.id)).forEach(node=>list.append(html('li',node.label)));
  text.append(list);figure.append(plot,text);if(spec.recovered)originalSource(figure,source,'Diagram');root.append(figure);return figure;
}
