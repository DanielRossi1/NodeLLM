// Speech text: markdown to speakable prose, streaming sentence splitter, language detection (Italian and English).
import assert from 'node:assert/strict';
import { speakableText, splitSentences, createSentenceSplitter, detectLanguage } from '../web/speech-text.js';

const prose = speakableText([
  '# Risultato',
  'Ecco **il codice**:',
  '```js', 'const x = 1;', '```',
  'Vedi [la documentazione](https://example.com/docs) e `npm install`.',
  'La formula $E=mc^2$ resta fuori; anche \\(a+b\\) e $$\\sum x$$.',
  '| colonna | valore |', '|---|---|', '| a | 1 |',
  '- primo punto', '- secondo ![grafico](chart.png)',
  'Fonte: https://a.example/path e <https://b.example>. Nota [1].',
].join('\n'));
assert.equal(prose.includes('const x'), false, 'fenced code is dropped');
assert.equal(prose.includes('npm install'), false, 'inline code is dropped');
assert.equal(/https?:|example\.com|chart\.png/.test(prose), false, 'URLs and image links are dropped');
assert.equal(/E=mc|\\sum|a\+b/.test(prose), false, 'LaTeX is dropped');
assert.equal(/colonna|\|/.test(prose), false, 'tables are dropped');
assert.ok(prose.includes('Risultato') && prose.includes('il codice') && prose.includes('la documentazione'), 'prose and link text are kept');
assert.ok(prose.includes('primo punto') && prose.includes('secondo'), 'list items keep their words');
assert.equal(speakableText('Chiusa\n```python\nprint(1)'), 'Chiusa', 'an unclosed code block at the end of a stream is dropped');
assert.equal(speakableText('Il prezzo è $5 e $10 oggi'), 'Il prezzo è $5 e $10 oggi'.replace(/\$5 e \$10/, '$5 e $10'), 'currency signs are kept');

// Sentence splitting, complete text
assert.deepEqual(splitSentences('Ciao mondo. Come stai? Bene!'), ['Ciao mondo.', 'Come stai?', 'Bene!']);
assert.deepEqual(splitSentences('Il Dott. Rossi arriva alle 3.5 in punto, es. domani. Poi riparte.'), ['Il Dott. Rossi arriva alle 3.5 in punto, es. domani.', 'Poi riparte.']);
assert.deepEqual(splitSentences('Mr. Smith paid $5.00 today. Done'), ['Mr. Smith paid $5.00 today.', 'Done']);
assert.deepEqual(splitSentences('Lui ha detto "Va bene." Poi è uscito.'), ['Lui ha detto "Va bene."', 'Poi è uscito.']);
assert.deepEqual(splitSentences('Prima riga\nSeconda riga senza punto\nTerza.'), ['Prima riga', 'Seconda riga senza punto', 'Terza.']);
assert.deepEqual(splitSentences('Wait... really? Yes.'), ['Wait...', 'really?', 'Yes.']);
assert.deepEqual(splitSentences('Versione 2.0 esce domani.'), ['Versione 2.0 esce domani.']);
assert.deepEqual(splitSentences('Il file e.g. README è pronto.'), ['Il file e.g. README è pronto.']);

// Streaming: sentences come out as tokens arrive, the trailing one at flush
const stream = createSentenceSplitter();
const emitted = [];
for (const delta of ['Ciao', '! Come ', 'stai? Bene', '.', ' Fine']) emitted.push(...stream.push(delta));
assert.deepEqual(emitted, ['Ciao!', 'Come stai?', 'Bene.']);
assert.deepEqual(stream.flush(), ['Fine']);
const decimal = createSentenceSplitter();
assert.deepEqual([...decimal.push('Costa 3.'), ...decimal.push('14 metri. ')], ['Costa 3.14 metri.']);
assert.deepEqual(decimal.flush(), []);
const long = createSentenceSplitter({ maximumLength: 20 });
const longParts = [...long.push('parola '.repeat(12)), ...long.flush()];
assert.ok(longParts.length > 1 && longParts.every(part => part.length <= 40), 'long runs without punctuation are cut at spaces');

// Language
assert.equal(detectLanguage('Questo è un test e non è difficile per il lettore'), 'it');
assert.equal(detectLanguage('This is a test and you can read it with your eyes'), 'en');
assert.equal(detectLanguage('Hola, ¿cómo estás? Los datos son para ti, gracias'), 'es');
assert.equal(detectLanguage('ok'), '');
assert.equal(detectLanguage('Привет, как дела'), 'ru');
console.log('Speech text checks passed: markdown filter, sentence splitter (Italian and English, streaming), language detection');
