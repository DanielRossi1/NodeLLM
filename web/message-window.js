// Heights are view estimates until measured, never model-token or memory estimates.
export function estimatedHeight(message,width,gap) {
  const columns=Math.max(12,Math.floor(width/8));
  const lines=Math.max(1,Math.ceil(message.text.length/columns),(message.text.match(/\n/g)||[]).length+1);
  return Math.min(8000,Math.max(76,lines*27+52))+gap;
}
export function prefixHeights(messages,height) {
  const positions=[0];for(const message of messages)positions.push(positions.at(-1)+height(message));return positions;
}
export function locate(positions,offset) {
  let left=0,right=positions.length-1;
  while(left<right){const mid=Math.ceil((left+right)/2);if(positions[mid]<=offset)left=mid;else right=mid-1;}
  return Math.min(left,Math.max(0,positions.length-2));
}
export function visibleIndices(positions,offset,viewport,focused=null) {
  const count=positions.length-1;if(!count)return [];
  const start=locate(positions,Math.max(0,offset-600));
  const end=Math.min(count,locate(positions,offset+viewport+600)+1,start+64);
  const indices=Array.from({length:end-start},(_,i)=>start+i);
  if(Number.isInteger(focused) && focused>=0 && focused<count && !indices.includes(focused))indices.push(focused);
  return indices.sort((a,b)=>a-b);
}
