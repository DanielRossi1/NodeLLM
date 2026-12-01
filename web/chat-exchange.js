/** The selected question and all its answers/tool records, ending before the next question. */
export function range(messages,index) {
  if(!Number.isInteger(index) || index<0 || index>=messages.length)throw Error('Message is unavailable.');
  let start=index;while(start>0 && messages[start].type!=='user')start--;
  if(messages[start].type!=='user')start=index;
  let end=index+1;while(end<messages.length && messages[end].type!=='user')end++;
  return {start,count:end-start};
}
export function without(messages,index) {const {start,count}=range(messages,index);return [...messages.slice(0,start),...messages.slice(start+count)];}
