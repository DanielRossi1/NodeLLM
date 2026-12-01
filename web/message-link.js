/** Shared URL policy for model citations and tool sources. Never interpret model HTML. */
export function link(title,address) {
  try {
    const url=new URL(address);
    if(!['http:','https:'].includes(url.protocol) || url.username || url.password)return null;
    const node=document.createElement('a');node.textContent=title;node.href=url.href;node.target='_blank';node.rel='noopener noreferrer';return node;
  }catch{return null;}
}
