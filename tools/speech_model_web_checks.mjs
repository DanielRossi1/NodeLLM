// Speech models in the Models page: kind and filter membership, language capability, RAM line and the filter markup.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { modelKind, inFilter, filterCount, speechLanguage, KIND_FILTERS } from '../web/model-kind.js';
import { revealResults } from '../web/search-reveal.js';
import { speechLine } from '../web/model-speech.js';
import { speechComponent } from '../web/status-hardware.js';

const speech = { architecture: 'whisper', speech: { multilingual: true } };
const english = { architecture: 'whisper', speech: { multilingual: false } };
const text = { architecture: 'llama' };
const image = { architecture: null, imageFamily: 'sd1' };
const projector = { architecture: 'clip' };
const model = descriptor => ({ id: 'x', descriptor });

assert.deepEqual(KIND_FILTERS, ['all', 'text', 'image', 'speech', 'tts']);
assert.equal(modelKind(model(speech)), 'speech');
assert.equal(modelKind(model(english)), 'speech');
assert.equal(modelKind(model(text)), 'text');
assert.equal(modelKind(model(image)), 'image');
assert.equal(modelKind(model(projector)), 'projector');

// Speech models are listed only under Speech; the text filter keeps chat models and projectors and never speech.
assert.equal(inFilter(model(speech), 'speech'), true);
assert.equal(inFilter(model(speech), 'text'), false, 'speech never appears under Text');
assert.equal(inFilter(model(speech), 'image'), false);
assert.equal(inFilter(model(speech), 'all'), true);
assert.equal(inFilter(model(text), 'speech'), false);
assert.equal(inFilter(model(projector), 'text'), true, 'projector rows stay in the Text list, as before');
assert.equal(inFilter(model(projector), 'image'), false);

// Language capability is explicit both ways.
assert.equal(speechLanguage(speech.speech), 'Multilingual');
assert.equal(speechLanguage(english.speech), 'English only');
assert.equal(speechLanguage(undefined), null);

// RAM line: labelled as an estimate, verdict from the fit.
const fits = speechLine({ fit: 'LIKELY_FITS', estimatedBaseBytes: 300 * 2 ** 20, ramAvailableBytes: 4 * 2 ** 30, weightsBytes: 2 ** 20 });
assert.match(fits.text, /Estimated RAM: 0\.29 GiB \(estimate\)/);
assert.equal(fits.state, 'LIKELY_FITS');
const short = speechLine({ fit: 'INSUFFICIENT', estimatedBaseBytes: 2 ** 31, ramAvailableBytes: 2 ** 30, weightsBytes: 2 ** 30 });
assert.equal(short.state, 'INSUFFICIENT', 'insufficient RAM is shaded like other models');
const unknown = speechLine(null);
assert.equal(unknown.state, 'UNKNOWN');
assert.match(unknown.text, /Estimated RAM unknown/);

// Markup: the Models filter offers Speech next to the other kinds; the fit and the row use the speech attributes.
const pages = readFileSync(new URL('../web/workspace-pages.js', import.meta.url), 'utf8');
assert.match(pages, /data-kind-filter="speech"[^>]*>Speech<\/button>/, 'the filter has a Speech button');
const library = readFileSync(new URL('../web/model-library.js', import.meta.url), 'utf8');
assert.match(library, /card\.dataset\.speechModel='true'/, 'speech rows are marked');
assert.match(library, /\/api\/admin\/models\/speech/, 'speech selection uses the master-only route');
// Status memory component: absent without a selection, labelled an estimate until measured, named by the library name.
assert.equal(speechComponent(null), null, 'no selection: no Status component');
assert.equal(speechComponent({ activeId: null, residentBytes: null }), null, 'an empty selection shows nothing');
assert.equal(speechComponent({ activeId: 'a', activeName: 'Tiny', residentBytes: 300 * 2 ** 20, measured: false }), 'Tiny · 300 MiB (estimate)');
assert.equal(speechComponent({ activeId: 'a', activeName: 'Tiny', residentBytes: 300 * 2 ** 20, measured: true }), 'Tiny · 300 MiB (measured)');
assert.equal(speechComponent({ activeId: 'a', activeName: 'Tiny', residentBytes: 0, estimateBytes: 300 * 2 ** 20, measured: false }), 'Tiny · Not in RAM · about 300 MiB when used (estimate)', 'a model not in RAM is not shown as 0 MiB');
assert.equal(speechComponent({ activeId: 'a', activeName: null, residentBytes: null, measured: false }), 'a · estimate unavailable');
const statusMarkup = readFileSync(new URL('../web/status-hardware.js', import.meta.url), 'utf8');
assert.match(statusMarkup, /id="resource-speech-row"[^>]*hidden><span>Speech-to-text model<\/span><strong id="resource-speech">/, 'Status has a hidden speech row');
const modelMemory = readFileSync(new URL('../web/model-memory.js', import.meta.url), 'utf8');
assert.match(modelMemory, /speechResidentBytes>0\?\[\['Speech-to-text model, resident \(estimate\)'/, 'the RAM breakdown lists the resident speech estimate');
// Regression: a text "Stop reading" button beside Stop response squeezed the composer to a one-word-wide column on a phone.
// The player is now a pill outside the composer form, so its text Stop button never competes with the composer actions.
const chatViews = readFileSync(new URL('../web/views.js', import.meta.url), 'utf8');
const pillAt = chatViews.indexOf('id="speech-player"'), composerAt = chatViews.indexOf('<form class="composer"');
assert.ok(pillAt > 0 && pillAt < composerAt, 'the read-aloud player pill sits above the composer form, not inside it');
assert.match(chatViews, /id="speech-player"[^>]*role="status" aria-live="polite"[^>]*hidden>/, 'the player is a hidden-by-default live region');
assert.match(chatViews, /<button type="button" id="speech-stop" class="speech-player-stop" aria-label="Stop reading aloud">Stop<\/button>/, 'Stop is a labelled text button of the pill');
assert.doesNotMatch(chatViews, /speech-stop"[^>]*composer-action/, 'Stop reading is no longer a composer action');
console.log('Speech model web checks passed: kind, filter membership, language, RAM line, filter markup, Status speech component');

// The kind badges count exactly the rows each list shows: the projector sits in Text and All (run d: All (4) listed 5 rows).
const mixed = [model(text), model(text), model(projector), model(speech), model(image)];
for (const filter of KIND_FILTERS) assert.equal(filterCount(mixed, filter), mixed.filter(entry => inFilter(entry, filter)).length);
assert.deepEqual(KIND_FILTERS.map(filter => filterCount(mixed, filter)), [5, 3, 1, 1, 0]);

// The wire form of a speech header carries `multilingual` (the node serializes it from the vocabulary; run d showed English only for 51865).
assert.equal(speechLanguage({ vocabularySize: 51865, multilingual: true }), 'Multilingual');

// Submitting a search closes the keyboard and scrolls the results into view.
const calls = [];
revealResults({ input: { blur: () => calls.push('blur') }, results: { scrollIntoView: options => calls.push(options.block) } });
assert.deepEqual(calls, ['blur', 'start']);
