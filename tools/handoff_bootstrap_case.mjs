// Execute production bootstrap + actual access modules with isolated mocked DOM/transport.
import vm from 'node:vm';
import {readFileSync} from 'node:fs';
export async function check(scenario){
const root=new URL('../',import.meta.url), here=new URL('./',import.meta.url);
const oldKey='00000000-0000-4000-8000-000000000000.'+'A'.repeat(43);
const newKey='00000000-0000-4000-8000-000000000001.'+'B'.repeat(43);
const events=[], elements=new Map();
const element=()=>({dataset:{},hidden:false,value:'',checked:false,setAttribute(){},append(){},replaceChildren(){},
 querySelectorAll(){return [];},addEventListener(){},showModal(){this.open=true;},close(){this.open=false;}});
const location={origin:'https://192.0.2.1:8080',pathname:'/',search:'',hash:(scenario.startsWith('handoff')||scenario.startsWith('blocked'))?'#key='+newKey:scenario.startsWith('invalid')?'#key=invalid':'#other'};
location.replace=()=>{throw new Error('Injected fixture failure');};
const store=new Map(scenario.endsWith('saved')?[['nodellm-client-access-v1',JSON.stringify({version:1,secret:oldKey})]]:[]);
const context=vm.createContext({console,setTimeout,clearTimeout,AbortController,location,
 document:{body:element(),addEventListener(){},querySelector(s){if(!elements.has(s))elements.set(s,element());return elements.get(s);},
 createElement:element,createTextNode:()=>element()},
 localStorage:{getItem:k=>store.get(k)??null,setItem:(k,v)=>store.set(k,v),removeItem:k=>store.delete(k)},
 history:{replaceState(){if(scenario.startsWith('blocked'))throw new Error('Injected fixture failure');events.push({kind:'fragment-clear'});location.hash='';}},
 window:{location,innerHeight:800,addEventListener(){},confirm:()=>true},
 fetch:async(path,options)=>{events.push({kind:'request',path,usesSavedKey:options.headers.Authorization==='Bearer '+oldKey,
 usesHandedKey:options.headers.Authorization==='Bearer '+newKey});return {ok:true,json:async()=>({nativeMasterAccess:false})};},
 recordDependency(){events.push({kind:'dependency-evaluated',fragmentStillPresent:!!location.hash});}});
context.window.history=context.history;
const sources={
 'app.js':readFileSync(new URL('../web/app.js',here),'utf8'),
 'key-handoff.js':readFileSync(new URL('../web/key-handoff.js',here),'utf8'),
 'views.js':"recordDependency();export const chat=()=>'',node=chat,models=chat,admin=chat,profile=chat;",
 'work-ui.js':"export const install=()=>{},clear=()=>{},bind=()=>()=>{};",
 'chat.js':"export const busy=()=>false,reset=async()=>{},open=async()=>{},bind=()=>()=>{};",
 'chat-draft.js':"export const install=()=>{},clear=()=>{};",
 'history-drawer.js':"export const bind=()=>({close(){},open(){}});",
 'node-state.js':"export const refresh=()=>{};",
 'theme.js':"export const initializeTheme=()=>{};",
 'theme-sync.js':"export const syncThemeWithAccount=async()=>{},bindThemeChoiceSaving=()=>{};",
 'navigation-icons.js':"export const navigationIcon=()=>({});"
};
for(const n of ['status-page','models-page','administration','personal-settings'])sources[n+'.js']='export const bind=()=>()=>{};';
for(const n of ['api.js','native.js','remembered-access.js'])sources[n]=readFileSync(new URL('web/'+n,root),'utf8');
const cache=new Map();
function get(name){if(!cache.has(name)){const source=sources[name]??readFileSync(new URL('../web/'+name,here),'utf8');cache.set(name,new vm.SourceTextModule(source,{context,identifier:name}));}return cache.get(name);}
const app=get('app.js');await app.link(name=>get(name.replace('./','')));await app.evaluate();
await new Promise(resolve=>setTimeout(resolve,0));
if(scenario.startsWith('blocked')){const form=elements.get('#login-form');await form.onsubmit({preventDefault(){},currentTarget:{querySelector:()=>element()}});}
const expectSavedRestore=!scenario.startsWith('blocked')&&!scenario.startsWith('handoff')&&scenario.endsWith('saved');
const auth=events.filter(e=>e.kind==='request');
const report={scenario,scope:'HOST_MOCKED_TRANSPORT_PRIVATE_APP_BOOTSTRAP_NOT_BROWSER_OR_DEVICE',events,
 noCredentialSubmittedByUser:true,signInPrefilledWithHandedKey:elements.get('#api-key')?.value===newKey,
 rememberUnchecked:elements.get('#remember-access').checked===false,
 connectedWithPreviousSavedIdentity:get('api.js').namespace.connected(),
 expectedSavedRestore:expectSavedRestore,passed:auth.length===(expectSavedRestore?1:0)&&(!expectSavedRestore||auth[0].usesSavedKey)&&get('api.js').namespace.connected()===expectSavedRestore&&(!scenario.startsWith('handoff')||(elements.get('#api-key')?.value===newKey&&elements.get('#remember-access').checked===false)),productChanged:false};
if(!report.passed) throw Error(JSON.stringify(report));
return report;
}
