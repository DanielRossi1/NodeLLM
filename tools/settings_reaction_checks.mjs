import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

const read = path => readFileSync(new URL(`../${path}`, import.meta.url), 'utf8');
const settings = read('web/personal-settings.js');
assert.equal(/speak-answers|speakAnswers|setAutoRead|Read answers aloud/.test(settings), false, 'no automatic read-aloud preference in the settings (the model speaks only in live mode)');
assert.match(settings, /if \(!voiceSelect\.isConnected\) return;/, 'refreshVoices tolerates a page that was left');
assert.equal(settings.includes("document.querySelector('#voice-heading')"), false, 'no dereference of a page that may be gone');
assert.match(read('web/message-actions.js'), /readAloud\(copyText\(message\),message\);note\.textContent=result\?\.ok/, 'read-aloud result is optional');
console.log('Settings reaction checks passed');
