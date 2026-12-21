// Speaking while the model writes, web side (speech-sentences.js): the same sentence rules as the node's SpokenSentenceStream and the single chunk policy of SpeechChunks.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { ABBREVIATIONS, NUMBERED_ABBREVIATIONS } from '../web/speech-text.js';
import { createSentenceStream, planChunks, MINIMUM_CHARS, LONG_CHARS, FIRST_SPLIT_FROM, HARD_CHARS } from '../web/speech-sentences.js';

const batch = text => { const stream = createSentenceStream(); return [...stream.update(text), ...stream.finish(text)]; };
function grown(text, step) {
  const stream = createSentenceStream(), out = [];
  for (let at = 0; at < text.length;) { at = Math.min(text.length, at + step); out.push(...stream.update(text.slice(0, at).trimEnd())); }
  return [...out, ...stream.finish(text)];
}
function same(text, expected) {
  assert.deepEqual(batch(text), expected, 'batch');
  for (const step of [1, 2, 3, 7, 25]) assert.deepEqual(grown(text, step), expected, `step ${step}`);
}

same('Ciao, sono qui per aiutarti. Il valore di pi greco è 3.14 e costa 1.000 euro. Vedi es. questo caso, ecc. e basta. Fine della prova!',
  ['Ciao, sono qui per aiutarti.', 'Il valore di pi greco è 3.14 e costa 1.000 euro.', 'Vedi es. questo caso, ecc. e basta.', 'Fine della prova!']);
same('Il Sig. Rossi e la Dott.ssa Bianchi sono arrivati. Hanno chiesto di J. Smith? Nessuno ha risposto...  Poi tutto è finito bene.',
  ['Il Sig. Rossi e la Dott.ssa Bianchi sono arrivati.', 'Hanno chiesto di J. Smith?', 'Nessuno ha risposto...', 'Poi tutto è finito bene.']);
same('Dr. Smith met Mr. Jones at 5 p.m. today, e.g. in the lobby. Visit https://example.com/a.b?x=1 for details. Open main.kt now. Done.',
  ['Dr. Smith met Mr. Jones at 5 p.m. today, e.g. in the lobby.', 'Visit for details. Open main.kt now.', 'Done.']);
same('Ecco i passi:\n1. Apri il file di configurazione\n2. Modifica il valore indicato\n\nPoi salva tutto e riavvia il servizio.',
  ['Ecco i passi: Apri il file di configurazione', 'Modifica il valore indicato', 'Poi salva tutto e riavvia il servizio.']);
same('Questa frase è scritta su due righe\ncon un a capo morbido nel mezzo.', ['Questa frase è scritta su due righe con un a capo morbido nel mezzo.']);
same('Ecco il codice di esempio:\n```kotlin\nval x = 1. Poi 2.\nprintln(x)\n```\nQuesto è tutto per ora.', ['Ecco il codice di esempio:', 'Questo è tutto per ora.']);

{ // an open code block waits; text before it is read
  const stream = createSentenceStream();
  assert.deepEqual(stream.update('Ecco il codice di esempio:\n```kotlin\nval x = 1. Poi 2.\nprint'), ['Ecco il codice di esempio:']);
  assert.deepEqual(stream.update('Ecco il codice di esempio:\n```kotlin\nval x = 1. Poi 2.\nprintln(x)\n```\nFine del discorso qui.'), []);
  assert.deepEqual(stream.finish('Ecco il codice di esempio:\n```kotlin\nval x = 1. Poi 2.\nprintln(x)\n```\nFine del discorso qui.'), ['Fine del discorso qui.']);
}
{ // long text without a full stop is cut at the first comma after 200 characters, else at a space after 300
  const head = 'abcde '.repeat(35), stream = createSentenceStream();
  assert.deepEqual(stream.update(head + 'fine, poi altro testo senza punto che continua ancora'), [(head + 'fine,').trim()]);
  const none = createSentenceStream().update('parola '.repeat(60).trimEnd());
  assert.ok(none.length === 1 && none[0].length >= 300 && none[0].length <= 330);
}
{ // a rewritten answer never repeats or continues from stale text
  const stream = createSentenceStream();
  assert.deepEqual(stream.update('Prima frase di prova completa. Seconda'), ['Prima frase di prova completa.']);
  assert.deepEqual(stream.update("Tutta un'altra risposta del modello. Seconda"), []);
  assert.equal(stream.diverged(), true);
  assert.deepEqual(stream.finish('Qualsiasi'), []);
}
{ // a shorter snapshot (a half-written marker cut away, no text between two turns) is ignored, never a rewrite; the stream keeps cutting afterwards
  const stream = createSentenceStream();
  assert.deepEqual(stream.update('Prima frase di prova completa. Seconda'), ['Prima frase di prova completa.']);
  assert.deepEqual([...stream.update(''), ...stream.update('Prima')], []);
  assert.equal(stream.diverged(), false);
  assert.deepEqual(stream.update('Prima frase di prova completa. Seconda frase che continua dopo. Terza'), ['Seconda frase che continua dopo.']);
}
{ // parity with the node's cutter: the same fixtures (SpokenSentenceStreamChecks.kt runs them too) and the same abbreviation lists
  for (const fixture of JSON.parse(readFileSync(new URL('./speech-sentence-fixtures.json', import.meta.url), 'utf8'))) same(fixture.text, fixture.sentences);
  const kotlin = readFileSync(new URL('../gateway/src/main/kotlin/nodellm/gateway/SpokenSentenceStream.kt', import.meta.url), 'utf8');
  const listOf = name => new Set([...new RegExp(`val ${name} = setOf\\(([^)]*)\\)`).exec(kotlin)[1].matchAll(/"([^"]+)"/g)].map(match => match[1]));
  assert.deepEqual([...listOf('ABBREVIATIONS')].sort(), [...ABBREVIATIONS].sort(), 'same abbreviations as the node');
  assert.deepEqual([...listOf('NUMBERED_ABBREVIATIONS')].sort(), [...NUMBERED_ABBREVIATIONS].sort(), 'same number-bound abbreviations as the node');
  for (const word of ['no', 'set', 'ed', 'al', 'col', 'ago', 'mar', 'est', 'gen', 'co', 'st', 'on']) assert.equal(ABBREVIATIONS.has(word), false, `${word} is an ordinary word, not an unconditional abbreviation`);
}
assert.deepEqual(batch(''), []);
assert.deepEqual(batch('---\n\n| a | b |\n|---|---|'), []);

// Chunk policy: whole sentences, short ones merged, long ones cut only at clause ends, a long first sentence cut early.
assert.deepEqual(planChunks([]), []);
assert.deepEqual(planChunks(['Uno.', 'Due.', 'Tre.']), ['Uno. Due. Tre.']);
const medium = 'Questa è una frase di media lunghezza che resta intera fino al punto.';
assert.deepEqual(planChunks([medium, medium, medium]), [medium, medium, medium]);
assert.deepEqual(planChunks(['Ciao!', 'Una frase di prova in italiano con il numero quarantadue.']), ['Ciao! Una frase di prova in italiano con il numero quarantadue.']);
const long = "Questa è una frase molto lunga, con diverse parti separate da virgole, che continua ancora per un po' di tempo, finché non arriva alla fine del discorso; poi ancora altre parole, e infine il punto.";
const cut = planChunks([long]);
assert.ok(cut.length >= 2 && cut.every(chunk => chunk.length <= LONG_CHARS) && cut.join(' ') === long);
assert.ok(cut.slice(0, -1).every(chunk => /[,;:]$/.test(chunk)), 'every cut follows a comma, semicolon or colon');
const firstLong = 'Una frase iniziale lunga che contiene molte parole ma una virgola dopo circa sessanta caratteri, poi continua ancora a lungo con altre parole fino a superare i centocinquanta caratteri totali.';
const opening = planChunks([firstLong]);
assert.equal(opening.length, 2);
assert.ok(opening[0].endsWith(',') && opening[0].length >= FIRST_SPLIT_FROM);
assert.equal(planChunks([firstLong], false).length, 1);
assert.ok(planChunks(['x '.repeat(400)]).every(chunk => chunk.length <= HARD_CHARS));
assert.ok(MINIMUM_CHARS === 20);
console.log('speech sentence checks passed');
