// Hugging Face search state kept for the browser session, so leaving the Models page does not discard results.
let session = { query: '', repositories: null, repo: null, variants: null };
export const hubSession = () => session;
export function rememberSearch(query, repositories) { session = { query, repositories, repo: null, variants: null }; }
export function rememberVariants(repo, variants) { session = { ...session, repo, variants }; }
export function forgetVariants() { session = { ...session, repo: null, variants: null }; }
