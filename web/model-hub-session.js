// Hugging Face search state kept for the browser session, so leaving the Models page does not discard results.
import { onUserReset } from './api.js';
let session = { query: '', repositories: null, repo: null, variants: null };
export const hubSession = () => session;
export function rememberSearch(query, repositories) { session = { query, repositories, repo: null, variants: null }; }
export function rememberVariants(repo, variants) { session = { ...session, repo, variants }; }
onUserReset(() => { session = { query: '', repositories: null, repo: null, variants: null }; });
