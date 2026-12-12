// Account theme sync: profile is the source across devices; localStorage is the local cache; unknown ids read as System.
import assert from 'node:assert/strict';
const cache = new Map();
const documentElement = { dataset: {} };
globalThis.document = { documentElement, querySelector: () => null };
globalThis.localStorage = { getItem: key => cache.get(key) ?? null, setItem: (key, value) => cache.set(key, String(value)), removeItem: key => cache.delete(key) };
globalThis.matchMedia = () => ({ matches: false, addEventListener() {} });
globalThis.location = { origin: 'https://node.example' };
const sent = [];
let profile = {};
let failProfile = false;
globalThis.fetch = async (path, options = {}) => {
  sent.push({ path, method: options.method ?? 'GET', body: options.body });
  if (path === '/api/session') return { ok: true, status: 200, headers: new Map(), json: async () => ({ nativeMasterAccess: false }) };
  if (failProfile) return { ok: false, status: 503, headers: new Map(), json: async () => ({ message: 'Node busy' }) };
  const body = options.method === 'PATCH' ? JSON.parse(options.body) : null;
  if (body) profile = { ...profile, ...body };
  return { ok: true, status: 200, headers: new Map(), json: async () => ({ ...profile }) };
};
const api = await import('../web/api.js');
const { syncThemeWithAccount, saveThemeChoice, normalizeTheme, bindThemeChoiceSaving } = await import('../web/theme-sync.js');
const { themePreference, setTheme } = await import('../web/theme.js');
const secret = 'k'.repeat(80);

assert.equal(normalizeTheme('light'), 'light');
assert.equal(normalizeTheme('neon'), 'system');
assert.equal(normalizeTheme(undefined), 'system');
await saveThemeChoice('sand');
assert.equal(sent.length, 0, 'signed-out browsers never send a profile request');
await syncThemeWithAccount();
assert.equal(sent.length, 0, 'signed-out sync is a no-op');

await api.connect(secret, { remember: false });
setTheme('dark'); profile = { theme: '' }; sent.length = 0;
await syncThemeWithAccount();
assert.deepEqual(sent.filter(item => item.method === 'PATCH').map(item => item.body), [JSON.stringify({ theme: 'dark' })], 'an account without a theme adopts the local choice once');
assert.equal(themePreference(), 'dark');

profile = { theme: 'ocean' }; sent.length = 0;
await syncThemeWithAccount();
assert.equal(themePreference(), 'ocean', 'the saved account theme wins on another device');
assert.equal(cache.get('nodellm-theme'), 'ocean', 'the local cache follows the account');
assert.equal(sent.filter(item => item.method === 'PATCH').length, 0, 'applying a remote theme does not write it back');

profile = { theme: 'neon' };
await syncThemeWithAccount();
assert.equal(themePreference(), 'system', 'an unknown stored id reads as System');

profile = { theme: 'forest' }; setTheme('forest');
sent.length = 0;
await saveThemeChoice('midnight');
assert.deepEqual(sent.at(-1), { path: '/api/profile', method: 'PATCH', body: JSON.stringify({ theme: 'midnight' }) });
profile = { theme: 'midnight' };

// Regression: the quick header toggle only set localStorage; the next account sync overwrote it with the old profile theme.
const handlers = {};
bindThemeChoiceSaving({ addEventListener: (type, handler) => { handlers[type] = handler; } });
sent.length = 0;
handlers['nodellm:theme-choice']({ detail: 'sand' });
await new Promise(resolve => setTimeout(resolve, 0));
await new Promise(resolve => setTimeout(resolve, 0));
assert.deepEqual(sent.filter(item => item.method === 'PATCH').map(item => item.body), [JSON.stringify({ theme: 'sand' })], 'quick toggle choice is saved to the profile');
profile = { theme: 'sand' };
await syncThemeWithAccount();
assert.equal(themePreference(), 'sand', 'the toggled theme survives the next account sync');

failProfile = true;
await assert.doesNotReject(syncThemeWithAccount(), 'a failing node never blocks sign-in');
await assert.rejects(saveThemeChoice('sand'), /Node busy/, 'the picker sees the save failure to report it');
failProfile = false;
console.log('Theme sync passed: account adoption, remote precedence, unknown ids as System, cache follows account and failures stay local');
