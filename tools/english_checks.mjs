import assert from 'node:assert/strict';
import {readFile} from 'node:fs/promises';
import * as views from '../web/views.js';
import {append as timestamp} from '../web/message-time.js';
const index=await readFile(new URL('../web/index.html',import.meta.url),'utf8');
assert.match(index,/<html lang="en">/);
for(const text of ['Open history','Your chats','New chat','Search chats','Rename chat','Sign in to the node','API key'])assert.ok(index.includes(text),text);
const surfaces=[views.chat(),views.node(),views.models(),views.admin(),views.profile()];
for(const [index,labels] of [
 [0,['How can I help?','Message NodeLLM','Send message','Edit message','Delete this exchange?','Approvals','Web search','Attach document']],
 [1,['Resources','Queue','Service and server','Battery','CPU cores and current clocks','Available / total']],
 [2,['Loaded model','Local models','Download from Hugging Face','Search for a model']],
 [3,['Clients and keys','Configuration']],
 [4,['General','Personalization','Data controls','Account','Token limits','The interface is in English. You can chat in any language.','Custom instructions']],
])for(const label of labels)assert.ok(surfaces[index].includes(label),label);
for(const surface of [index,...surfaces])assert.doesNotMatch(surface,/\b(?:Annulla|Elimina|Generali|Impostazioni|Accedi|Cronologia|Modelli|Messaggio|Approvazioni)\b/);
class Element {
 constructor(){this.children=[];this.attributes={};this.textContent='';}
 append(...nodes){this.children.push(...nodes);}
 setAttribute(key,value){this.attributes[key]=value;}
}
globalThis.document={createElement:()=>new Element()};
const root=new Element();timestamp(root,Date.UTC(2026,9,15,12));
assert.match(root.children[0].children[0].attributes['aria-label'],/Thursday, October 15, 2026/);
const appSource=await readFile(new URL('../web/app.js',import.meta.url),'utf8');
const styles=await readFile(new URL('../web/styles.css',import.meta.url),'utf8');
assert.match(appSource,/!\['node','admin','models'\]\.includes\(view\)/,'model management is master-only in the web UI');
assert.match(styles,/body\[data-native="false"\] \.main-nav\{display:none\}/,'clients get no bottom tab bar');
const shellStyles=await readFile(new URL('../web/chat-shell.css',import.meta.url),'utf8');
assert.match(shellStyles,/field-sizing:content/,'composer grows with its content');
assert.match(shellStyles,/\.chat-scroll\{[^}]*scrollbar-color:/,'chat scroller stays visible');
assert.match(styles,/@media\(min-width:1024px\)\{body\[data-native="false"\]:has\(\.history-drawer\.open\)\{padding-left:/,'wide clients pin the chat sidebar');
assert.ok(index.includes('id="drawer-profile"')&&index.includes('id="drawer-skills"'),'drawer footer reaches profile and skills');
console.log('English UI checks passed: declared language, five pages, accessible chat/history actions and dates independent of host locale');
