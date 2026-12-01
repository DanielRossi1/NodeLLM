const encoder=new TextEncoder();
export const jsonBytes=value=>encoder.encode(JSON.stringify(value)).length;
// Match Gson's HTML escaping too, so persisted snapshots fit either transport channel.
export const transportBytes=value=>encoder.encode(JSON.stringify(value).replace(/[<>&='\u2028\u2029]/g,char=>'\\u'+char.charCodeAt(0).toString(16).padStart(4,'0'))).length;
const bytes=transportBytes;
export function boundedText(text,budget) {
  if(bytes(text)<=budget)return text;
  let low=0,high=text.length;
  while(low<high){const middle=Math.ceil((low+high)/2);if(bytes(text.slice(0,middle))<=budget)low=middle;else high=middle-1;}
  if(low && /[\uD800-\uDBFF]/.test(text[low-1]))low--;
  return text.slice(0,low);
}
