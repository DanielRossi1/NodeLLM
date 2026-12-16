import {kindOf} from './chat-kind.js';
// Title metadata stays local; the authenticated backend returns only matching chat IDs.
export const fold=value=>value.normalize('NFKD').replace(/\p{M}/gu,'').toLocaleLowerCase('en').trim();
export function select(chats,archived,query='',bodyMatches=[],kind='all') {
  const families=new Map();
  for(const chat of chats){const id=chat.familyId||chat.id;if(!families.has(id))families.set(id,chat);}
  const text=fold(query);
  return [...families.values()].filter(chat=>!!chat.archived===archived && (kind==='all'||kindOf(chat)===kind) && (!text||fold(chat.title).includes(text)||bodyMatches.includes(chat.id)));
}
