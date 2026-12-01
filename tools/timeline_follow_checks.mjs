import assert from 'node:assert/strict';
import {El,fakeScroll} from './timeline_scroll_dom.mjs';
import {bind} from '../web/message-timeline.js';
import {estimatedHeight} from '../web/message-window.js';

// auto-follow tracks the reader. A scroll up is kept on the next poll, however close to the end it stops.
globalThis.document={createElement:tag=>new El(tag),activeElement:null};
globalThis.getComputedStyle=()=>({getPropertyValue:()=>'24'});
globalThis.requestAnimationFrame=()=>0; // renders are called explicitly, as a poll would
globalThis.window={addEventListener(){},removeEventListener(){}};
const draw=(row,message)=>{row.textContent=message.text;row.fixed=estimatedHeight(message,600,24);};
const scenario=(count)=>{
  const messages=Array.from({length:count},(_,index)=>({type:'assistant',text:`line ${index}`}));
  const {root,scroll}=fakeScroll();const timeline=bind(root,scroll,()=>messages,draw);
  timeline.render();
  const reader={
    top:()=>scroll.scrollTop,bottom:()=>scroll.scrollHeight-scroll.clientHeight,
    moveTo(top){scroll.scrollTop=top;scroll.dispatch('scroll');},
    poll(times=1){for(let index=0;index<times;index++)timeline.render();},
  };
  return {messages,timeline,reader};
};

{ // Scrolled up by less than the old 100px end threshold: stays up across polls.
  const {reader}=scenario(40);const bottom=reader.bottom();
  assert.equal(reader.top(),bottom,'starts at the newest message');
  reader.moveTo(bottom-50);reader.poll(2);
  assert.equal(reader.top(),bottom-50,'a 50px scroll up is not pulled back to the bottom');
}
{ // Scrolled further up: stays, including when the list grows underneath.
  const {messages,reader}=scenario(40);reader.moveTo(reader.bottom()-400);reader.poll();
  assert.equal(reader.top(),reader.bottom()+0-400,'a long scroll up holds');
  messages.push({type:'assistant',text:'new'});reader.poll();
  assert.ok(reader.top()<reader.bottom()-100,'new messages do not yank a reader above the end');
}
{ // Back at the bottom: the reader is followed again as new content arrives.
  const {messages,reader}=scenario(40);reader.moveTo(reader.bottom()-300);reader.poll();
  reader.moveTo(reader.bottom());messages.push({type:'assistant',text:'after return'});reader.poll();
  assert.equal(reader.top(),reader.bottom(),'returning to the bottom follows the newest message');
}
{ // Sending always shows the new exchange, wherever the reader was.
  const {messages,timeline,reader}=scenario(40);reader.moveTo(reader.bottom()-300);reader.poll();
  messages.push({type:'user',text:'sent'});timeline.follow();reader.poll();
  assert.equal(reader.top(),reader.bottom(),'sending jumps to the bottom');
}
console.log('Timeline follow checks passed: a scroll up holds across polls and new messages; returning to the bottom or sending resumes following');
