// Missing legacy timestamps remain missing; display timezone follows the viewing device.
export function append(root,value,open=false) {
  if (!Number.isSafeInteger(value) || value<=0 || value>253402300799999) return;
  const date=new Date(value), details=document.createElement('details'), summary=document.createElement('summary');
  details.className='message-time'; details.open=open;
  const clock=document.createElement('time'); clock.dateTime=date.toISOString();
  clock.textContent=date.toLocaleTimeString('en',{hour:'2-digit',minute:'2-digit',hourCycle:'h23'});
  const full=date.toLocaleString('en',{dateStyle:'full',timeStyle:'short'});
  summary.setAttribute('aria-label',full); summary.title=full; summary.append(clock);
  const description=document.createElement('span'); description.textContent=full;
  details.append(summary,description);root.append(details);
}
