// Save or share what the model drew. The chat keeps the live SVG; a PNG is rendered only when the user asks for it.
import * as native from './native.js';
const STYLE=['fill','fill-opacity','stroke','stroke-width','stroke-opacity','stroke-dasharray','stroke-linecap','stroke-linejoin','opacity',
  'font-family','font-size','font-weight','text-anchor','dominant-baseline','paint-order'];
const SCALE=2,PAD=24,MAXIMUM_PIXELS=4096;
const safeName=title=>(String(title||'').normalize('NFKD').replace(/[^\w\- ]+/g,'').trim().replace(/\s+/g,'-').slice(0,60)||'nodellm')+'';

/** Resolve live styles into SVG presentation attributes; inline style attributes are blocked by the page's CSP. */
export function standalone(plot){
  const copy=plot.cloneNode(true),source=[plot,...plot.querySelectorAll('*')],target=[copy,...copy.querySelectorAll('*')];
  source.forEach((node,i)=>{const style=getComputedStyle(node);target[i].removeAttribute('style');
    STYLE.forEach(name=>target[i].setAttribute(name,style.getPropertyValue(name)));
    target[i].removeAttribute('tabindex');});
  const [,,width,height]=(plot.getAttribute('viewBox')||'0 0 640 360').split(/\s+/).map(Number);
  copy.setAttribute('xmlns','http://www.w3.org/2000/svg');copy.setAttribute('width',width);copy.setAttribute('height',height);
  return {svg:new XMLSerializer().serializeToString(copy),width,height};
}

/** PNG of a chart or diagram figure: title, unit, plot and legend on the figure's own background. */
export async function render(figure){
  const plot=figure.querySelector('svg'),{svg,width,height}=standalone(plot),style=getComputedStyle(figure);
  const title=figure.querySelector('figcaption')?.textContent||'',unit=figure.getAttribute('data-chart-unit')||'',legend=[...figure.querySelectorAll('.chart-legend li')];
  const titleHeight=title?34:0,unitHeight=unit?24:0,legendHeight=legend.length?Math.ceil(legend.length/3)*24+8:0;
  const canvas=document.createElement('canvas'),w=width+PAD*2,h=height+PAD*2+titleHeight+unitHeight+legendHeight,scale=Math.min(SCALE,MAXIMUM_PIXELS/Math.max(w,h));
  canvas.width=Math.round(w*scale);canvas.height=Math.round(h*scale);
  const context=canvas.getContext('2d');context.scale(scale,scale);
  context.fillStyle=style.backgroundColor&&style.backgroundColor!=='rgba(0, 0, 0, 0)'?style.backgroundColor:getComputedStyle(document.body).backgroundColor;
  context.fillRect(0,0,w,h);context.fillStyle=style.color;context.textBaseline='top';
  if(title){context.font=`600 17px ${style.fontFamily}`;context.fillText(title,PAD,PAD,width);}
  if(unit){context.font=`13px ${style.fontFamily}`;context.fillText(`Unit: ${unit}`,PAD,PAD+titleHeight,width);}
  // A page-made blob: URL (CSP img-src 'self' blob:); data: images stay blocked.
  const url=URL.createObjectURL(new Blob([svg],{type:'image/svg+xml'})),image=new Image();image.src=url;
  try{await image.decode();}finally{URL.revokeObjectURL(url);}
  context.drawImage(image,PAD,PAD+titleHeight+unitHeight,width,height);
  legend.forEach((item,i)=>{const x=PAD+(i%3)*Math.floor(width/3),y=PAD+titleHeight+unitHeight+height+12+Math.floor(i/3)*24,key=item.querySelector('.chart-key');
    context.fillStyle=key?getComputedStyle(key).backgroundColor:style.color;context.fillRect(x,y+2,12,12);
    context.fillStyle=style.color;context.font=`13px ${style.fontFamily}`;context.fillText(item.textContent,x+18,y,Math.floor(width/3)-24);});
  return await new Promise((resolve,reject)=>canvas.toBlob(blob=>blob?resolve(blob):reject(Error('Could not render the image.')),'image/png'));
}

const base64=async blob=>{const bytes=new Uint8Array(await blob.arrayBuffer());let text='';
  for(let i=0;i<bytes.length;i+=0x8000)text+=String.fromCharCode(...bytes.subarray(i,i+0x8000));return btoa(text);};
/** Phone: system document picker or Android share sheet. Browser: download, or the browser's share sheet when it accepts files. */
export async function deliver(blob,name,share){
  if(native.available()){const reply=await native.exportFile(share?'share':'save',name,blob.type,await base64(blob));
    const result=JSON.parse(reply.body);if(reply.status>=400)throw Error(result.message);return share?'shared':result.saved?'saved':'cancelled';}
  const file=new File([blob],name,{type:blob.type});
  if(share&&navigator.canShare?.({files:[file]})){try{await navigator.share({files:[file],title:name});return 'shared';}catch(error){if(error?.name==='AbortError')return 'cancelled';throw error;}}
  const url=URL.createObjectURL(blob),anchor=document.createElement('a');anchor.href=url;anchor.download=name;anchor.hidden=true;
  document.body.append(anchor);anchor.click();anchor.remove();setTimeout(()=>URL.revokeObjectURL(url),30000);return share?'downloaded':'saved';
}

const NOTES={saved:'Saved.',shared:'Share sheet opened.',cancelled:'Cancelled.',downloaded:'This browser cannot share files: downloaded instead.'};
/** "Save image" and "Share" under a figure, or under an HTML block with [source] given as a file. */
export function actions(target,{title,source=null}={}){
  const bar=document.createElement('div');bar.className='export-actions';const note=document.createElement('span');note.className='small muted';note.setAttribute('role','status');
  const name=safeName(title||target.querySelector?.('figcaption')?.textContent)+(source==null?'.png':'.html');
  const make=(label,share)=>{const button=document.createElement('button');button.type='button';button.className='secondary';button.textContent=label;
    button.onclick=async()=>{bar.querySelectorAll('button').forEach(b=>b.disabled=true);note.textContent=share?'Preparing…':'Saving…';
      try{const blob=source==null?await render(target):new Blob([source],{type:'text/html'});note.textContent=NOTES[await deliver(blob,name,share)];}
      catch(error){note.textContent=error?.message||'Could not export.';}finally{bar.querySelectorAll('button').forEach(b=>b.disabled=false);}};return button;};
  bar.append(make(source==null?'Save image':'Save file',false),make('Share',true),note);return bar;
}
