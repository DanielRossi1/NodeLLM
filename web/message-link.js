/** Shared URL policy for model citations and tool sources. Never interpret model HTML. */
function privateHost(hostname) {
  const host=hostname.toLowerCase().replace(/^\[/,'').replace(/\]$/,'');
  if(host==='localhost'||host.endsWith('.localhost'))return true;
  const v4=host.match(/^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$/);
  if(v4){const a=+v4[1],b=+v4[2];return a===0||a===10||a===127||a>=224||(a===172&&b>=16&&b<=31)||(a===192&&b===168)||(a===169&&b===254);}
  if(host.includes(':')){const head=host.split(':')[0];return host==='::1'||head.startsWith('fe8')||head.startsWith('fe9')||head.startsWith('fea')||head.startsWith('feb')||head.startsWith('fc')||head.startsWith('fd');}
  return false;
}
export function link(title,address) {
  try {
    const url=new URL(address);
    if(!['http:','https:'].includes(url.protocol) || url.username || url.password || privateHost(url.hostname))return null;
    const node=document.createElement('a');node.textContent=title;node.href=url.href;node.target='_blank';node.rel='noopener noreferrer';return node;
  }catch{return null;}
}
