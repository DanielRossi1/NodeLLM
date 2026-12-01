const dayMs=86400000;
export const dayLabel=day=>new Date(day*dayMs).toLocaleDateString('en',{timeZone:'UTC',year:'numeric',month:'short',day:'numeric'});
export function summarize(data) {
  const total={requests:0,input:0,output:0,unknown:0,durationMs:0,firstTextMs:0,firstTextSamples:0,chat:0,api:0};
  const days=new Map(),models=new Map();
  for(const row of data.buckets || []){
    for(const key of ['requests','input','output','unknown','durationMs','firstTextMs','firstTextSamples'])total[key]+=row[key] || 0;
    const tokens=row.input+row.output;total[row.source==='api'?'api':'chat']+=tokens;
    days.set(row.day,(days.get(row.day)||0)+tokens);
    const model=models.get(row.model)||{name:row.model,tokens:0,requests:0};model.tokens+=tokens;model.requests+=row.requests;models.set(row.model,model);
  }
  return {total,days,activeDays:new Set((data.buckets||[]).filter(row=>row.requests>0).map(row=>row.day)).size,models:[...models.values()].sort((a,b)=>b.tokens-a.tokens || a.name.localeCompare(b.name))};
}
export function series(data,mode='daily') {
  const {days}=summarize(data),start=data.throughDay-364;
  const monday=day=>day-((day+3)%7);
  if(mode==='weekly'){
    const weeks=new Map();for(let d=start;d<=data.throughDay;d++){const w=monday(d);weeks.set(w,(weeks.get(w)||0)+(days.get(d)||0));}
    return [...weeks].map(([day,tokens])=>({day,tokens,label:`Week of ${dayLabel(day)}`}));
  }
  let running=0;
  return Array.from({length:365},(_,i)=>{const day=start+i;running+=days.get(day)||0;return {day,tokens:mode==='cumulative'?running:days.get(day)||0,label:dayLabel(day)};});
}
export const number=value=>Number(value).toLocaleString('en');
export const duration=ms=>`${Math.floor(ms/60000)}m ${Math.floor(ms/1000)%60}s`;
