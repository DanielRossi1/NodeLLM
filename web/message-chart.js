// Charts from a ```chart JSON block: the app draws them with DOM/SVG methods; model text is never markup or code.
import {decode,originalSource} from './visual-json.js';
import {shorten} from './visual-text.js';
const SVG='http://www.w3.org/2000/svg',W=640,H=320,PAD={left:52,right:16,top:16,bottom:44};
const svg=(tag,attributes={})=>{const node=document.createElementNS(SVG,tag);for(const [key,value] of Object.entries(attributes))node.setAttribute(key,String(value));return node;};
const html=(tag,text,className)=>{const node=document.createElement(tag);if(text!=null)node.textContent=text;if(className)node.className=className;return node;};

/** Validates a chart spec; returns a normalised copy or throws a reason a person can act on. */
export function parse(source){
  const decoded=decode(source),spec=decoded.value;
  if(!spec||typeof spec!=='object'||!['bar','line','pie'].includes(spec.type))throw Error('type must be bar, line or pie');
  const labels=spec.x??spec.labels;
  const x=Array.isArray(labels)?labels.map(value=>String(value)):[];
  if(!x.length||x.length>60)throw Error('x needs 1 to 60 labels');
  // Common explicit data shapes emitted by models: x/y and labels/datasets. No values or labels are inferred.
  let alternate=!('x' in spec)&&'labels' in spec;
  let series=spec.series;
  if(!('series' in spec)){
    if(Array.isArray(spec.datasets)){series=spec.datasets;alternate=true;}
    else if(Array.isArray(spec.y??spec.values)){series=[{name:spec.yLabel,values:spec.y??spec.values}];alternate=true;}
  }
  series=Array.isArray(series)?series:[];
  if(!series.length||series.length>6)throw Error('series needs 1 to 6 entries');
  const clean=series.map((item,index)=>{
    const values=Array.isArray(item?.values)?item.values:Array.isArray(item?.data)?item.data:[];
    if(!('values' in (item||{}))&&Array.isArray(item?.data))alternate=true;
    if(values.length!==x.length)throw Error(`series ${index+1} needs one value per label`);
    if(!values.every(value=>value===null||Number.isFinite(value)))throw Error('values must be numbers or null');
    if(!values.every(value=>value===null||value===0||Math.abs(value)>=1e-100&&Math.abs(value)<=1e100))throw Error('values exceed the supported numerical range (1e-100 to 1e100)');
    return {name:String(item.name??item.label??`Series ${index+1}`),values};
  });
  if(spec.type==='pie'&&(clean.length!==1||x.length>8||clean[0].values.some(value=>value!==null&&value<0)))throw Error('a pie needs one series of at most 8 non-negative values');
  if(spec.unit!=null&&typeof spec.unit!=='string')throw Error('unit must be literal text');
  const unit=spec.unit??'';if(unit.length>64)throw Error('unit must be at most 64 characters');
  return {type:spec.type,title:String(spec.title??''),unit,x,series:clean,recovered:decoded.recovered||alternate};
}
const format=(value,unit)=>value===null?'no value':`${Number(value).toLocaleString(undefined,Math.abs(value)>0&&Math.abs(value)<.01||Math.abs(value)>=1e9?{notation:'scientific',maximumFractionDigits:4}:{maximumFractionDigits:2})}${unit?` ${unit}`:''}`;
function ticks(low,high){
  const span=high-low||Math.abs(high)||1,step=10**Math.floor(Math.log10(span/4)),nice=[1,2,5,10].map(f=>f*step).find(s=>span/s<=5);
  const start=Math.floor(low/nice),end=Math.ceil(high/nice),values=[];for(let index=start;index<=end;index++)values.push(+(index*nice).toPrecision(12));return values;
}
function cartesian(plot,spec,readout){
  const all=spec.series.flatMap(s=>s.values).filter(v=>v!==null),scale=ticks(Math.min(0,...all),Math.max(0,...all));
  const low=scale[0],high=scale.at(-1),y=v=>PAD.top+(H-PAD.top-PAD.bottom)*(1-(v-low)/(high-low||1));
  const band=(W-PAD.left-PAD.right)/spec.x.length,cx=i=>PAD.left+band*(i+.5);
  for(const value of scale){plot.append(svg('line',{x1:PAD.left,x2:W-PAD.right,y1:y(value),y2:y(value),class:value===0?'chart-baseline':'chart-grid'}));
    const label=svg('text',{x:PAD.left-8,y:y(value)+4,'text-anchor':'end',class:'chart-axis'});label.textContent=format(value,'').trim();plot.append(label);}
  const every=Math.ceil(spec.x.length/8);
  spec.x.forEach((name,i)=>{if(i%every)return;const label=svg('text',{x:cx(i),y:H-PAD.bottom+18,'text-anchor':'middle',class:'chart-axis'});label.textContent=shorten(name,16);label.setAttribute('aria-label',name);const title=svg('title');title.textContent=name;label.append(title);plot.append(label);});
  spec.series.forEach((series,s)=>{
    if(spec.type==='bar'){
      const slot=band*.8/spec.series.length,width=slot*.82;
      series.values.forEach((value,i)=>{if(value===null)return;const top=Math.min(y(value),y(0)),height=Math.max(1,Math.abs(y(value)-y(0)));
        mark(plot,svg('rect',{x:cx(i)-band*.4+s*slot+(slot-width)/2,y:top,width,height,rx:Math.min(4,width/2),class:`chart-s${s}`}),readout,`${spec.x[i]}, ${series.name}: ${format(value,spec.unit)}`);});
    }else{
      const points=series.values.map((value,i)=>value===null?null:[cx(i),y(value)]);
      const path=points.reduce((d,p,i)=>p?d+`${d&&points[i-1]?'L':'M'}${p[0].toFixed(1)},${p[1].toFixed(1)}`:d,'');
      plot.append(svg('path',{d:path,class:`chart-line chart-s${s}`}));
      points.forEach((p,i)=>{if(p)mark(plot,svg('circle',{cx:p[0],cy:p[1],r:4,class:`chart-dot chart-s${s}`}),readout,`${spec.x[i]}, ${series.name}: ${format(series.values[i],spec.unit)}`);});
    }
  });
}
function pie(plot,spec,readout){
  const values=spec.series[0].values.map(v=>v??0),total=values.reduce((a,b)=>a+b,0);let angle=-Math.PI/2;const r=120,c=[W/2,H/2];
  if(!total){readout.textContent='No positive values to plot. See the data table.';return;}
  values.forEach((value,i)=>{if(!value)return;const next=angle+value/total*Math.PI*2,large=next-angle>Math.PI?1:0,at=a=>[c[0]+r*Math.cos(a),c[1]+r*Math.sin(a)];
    const [x1,y1]=at(angle),[x2,y2]=at(next-1e-6);
    mark(plot,svg('path',{d:`M${c[0]},${c[1]}L${x1.toFixed(1)},${y1.toFixed(1)}A${r},${r} 0 ${large} 1 ${x2.toFixed(1)},${y2.toFixed(1)}Z`,class:`chart-slice chart-s${i}`}),readout,
      `${spec.x[i]}: ${format(spec.series[0].values[i],spec.unit)} (${Math.round(value/total*100)}%)`);angle=next;});
}
// Every mark answers hover, tap and keyboard focus with a readout in text ink, never colour alone.
function mark(plot,node,readout,text){node.setAttribute('tabindex','0');node.setAttribute('aria-label',text);const show=()=>{readout.textContent=text;};
  for(const type of ['pointerenter','focus','click'])node.addEventListener(type,show);plot.append(node);}

/** Draws a chart into [root]; returns the figure, or false (drawing nothing) when the block is not a valid chart. */
export function draw(root,source){
  let spec;try{spec=parse(source);}catch{return false;}
  const figure=html('figure',null,'chart');figure.setAttribute('data-chart-unit',spec.unit);if(spec.title)figure.append(html('figcaption',spec.title,'chart-title'));
  const plot=svg('svg',{viewBox:`0 0 ${W} ${H}`,role:'img','aria-label':spec.title||'Chart',class:'chart-plot'}),readout=html('p','Tap or hover a mark to read its value.','chart-readout');
  readout.setAttribute('aria-live','polite');(spec.type==='pie'?pie:cartesian)(plot,spec,readout);figure.append(plot,readout);
  const names=spec.type==='pie'?spec.x:spec.series.map(s=>s.name);
  if(names.length>1){const legend=html('ul',null,'chart-legend');names.forEach((name,i)=>{const item=html('li');item.append(html('span',null,`chart-key chart-s${i}`),name);legend.append(item);});figure.append(legend);}
  const data=html('details',null,'chart-data'),table=html('table'),head=html('tr');data.append(html('summary','Data table'));
  head.append(html('th','Label'),...spec.series.map(s=>html('th',s.name)));table.append(head);
  spec.x.forEach((name,i)=>{const row=html('tr');row.append(html('td',name),...spec.series.map(s=>html('td',format(s.values[i],spec.unit))));table.append(row);});
  data.append(table);figure.append(data);if(spec.recovered)originalSource(figure,source,'Chart');root.append(figure);return figure;
}
