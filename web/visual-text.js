// Only the drawn preview is shortened; callers retain full labels in data, descriptions and tooltips.
export function shorten(value,limit){const text=Array.from(value);return text.length>limit?text.slice(0,limit-1).join('')+'…':value;}
export function wrapLabel(value,width=20,count=2){
  const words=value.split(/\s+/),lines=[''];let more=false;
  outer:for(const word of words){
    const letters=Array.from(word),chunks=[];for(let i=0;i<letters.length;i+=width)chunks.push(letters.slice(i,i+width).join(''));
    for(const chunk of chunks){
      const next=(lines.at(-1)+' '+chunk).trim();
      if(Array.from(next).length>width&&lines.at(-1)){
        if(lines.length===count){more=true;break outer;}lines.push(chunk);
      }else lines[lines.length-1]=next;
    }
  }
  if(more)lines[lines.length-1]=shorten(lines.at(-1)+'…',width);
  return lines;
}
