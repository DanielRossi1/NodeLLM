/** Shared URL policy for model citations and tool sources. Never interpret model HTML. */
function privateHost(hostname) {
  const host=hostname.toLowerCase().replace(/^\[/,'').replace(/\]$/,'');
  if(host==='localhost'||host.endsWith('.localhost'))return true;
  const v4=host.match(/^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$/);
  if(v4){const a=+v4[1],b=+v4[2],c=+v4[3];return a===0||a===10||a===127||a>=224||(a===172&&b>=16&&b<=31)||(a===192&&b===168)||(a===169&&b===254)||(a===100&&b>=64&&b<=127)||(a===192&&b===0)||(a===198&&(b===18||b===19||(b===51&&c===100)))||(a===203&&b===0&&c===113);}
  if(host.includes(':')){const parts=host.split(':'),head=parts[0];return host==='::1'||host==='::'||head.startsWith('fe8')||head.startsWith('fe9')||head.startsWith('fea')||head.startsWith('feb')||head.startsWith('fc')||head.startsWith('fd')||host.startsWith('::ffff:')||(head==='64'&&parts[1]==='ff9b')||(head==='2001'&&parts[1]==='db8');}
  return false;
}
/** Scheme-only check for node-issued addresses: absolute http(s) or relative URLs. LAN hosts stay allowed. */
export function isWebAddress(address) {
  try { return ['http:','https:'].includes(new URL(address,'https://relative.invalid/').protocol); } catch { return false; }
}
export function link(title,address) {
  try {
    const url=new URL(address);
    if(!['http:','https:'].includes(url.protocol) || url.username || url.password || privateHost(url.hostname))return null;
    const node=document.createElement('a');node.textContent=title;node.href=url.href;node.title=url.host;node.target='_blank';node.rel='noopener noreferrer';return node;
  }catch{return null;}
}
