import {fold} from './history-search.js';
// Bounded server batches; closing, typing or changing identity invalidates late results.
export function bind(client,current,publish) {
 let revision=0,timer;
 function cancel(){clearTimeout(timer);revision++;}
 function update(query,archived){
  cancel();const captured=revision,needle=fold(query);publish({matches:[],searching:false,error:''});
  if(needle.length<2)return;
  timer=setTimeout(async()=>{
   const valid=()=>captured===revision&&current();if(!valid())return;
   const request=client(),matches=new Set();let cursor;
   publish({matches:[],searching:true,error:''});
   try{
    do{
     const result=await request('/api/chats/search',{method:'POST',body:JSON.stringify({query,archived,...(cursor?{cursor}:{})})});
     if(!valid())return;
     if(result.next&&JSON.stringify(result.next)===JSON.stringify(cursor))throw Error('Search did not advance. Try again.');
     result.matches.forEach(id=>matches.add(id));cursor=result.next;
     publish({matches:[...matches],searching:!!cursor,error:''});
    }while(cursor);
   }catch(error){if(valid())publish({matches:[],searching:false,error:error.message});}
  },220);
 }
 return {update,cancel};
}
