// Drawer rules for chat kinds: which rows a filter shows, the counts per filter and the accessible kind label.
import {select} from './history-search.js';
import * as api from './api.js';
import {kindOf, validFilter, defaultFilter} from './chat-kind.js';

// The account's saved drawer filter, read from the profile at sign-in (theme-sync.js) and saved on each change.
let saved = null;
export const savedFilter = () => saved;
export const rememberFilter = value => { saved = validFilter(value); };
// A sign-out or key change forgets the previous user's filter; the next user's saved value comes from their profile at sign-in.
api.onUserReset(() => { saved = null; });

/** The filter in effect: the user's saved choice when valid, otherwise the kind of the loaded model (or All). */
export const effectiveFilter = (saved, models) => validFilter(saved) ?? defaultFilter(models);

/** A kind pill while searching: a search ignores the filter, so no pill is pressed and the pills are disabled until the search is cleared. */
export const pillState = (kind, filter, searching) => ({ pressed: !searching && kind === filter, disabled: searching });

/** Rows for the drawer. A search covers every kind, so a filter only narrows a plain browse. */
export function visibleChats(chats, archived, query, bodyMatches, filter) {
  return select(chats, archived, query, bodyMatches, query.trim() ? 'all' : filter);
}

/** Counts per filter for the current scope (archived view and search), before the kind filter. */
export function kindCounts(chats, archived, query, bodyMatches) {
  const counts = { all: 0, text: 0, image: 0 };
  for (const chat of select(chats, archived, query, bodyMatches)) { counts.all++; counts[kindOf(chat)]++; }
  return counts;
}

export const kindLabel = chat => (kindOf(chat) === 'image' ? 'Image chat' : 'Text chat');
