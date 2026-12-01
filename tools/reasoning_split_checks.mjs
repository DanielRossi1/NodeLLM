// Shared fixtures for the reasoning split: the same JSON drives the Kotlin check (ReasoningSplitFixtureChecks.kt).
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {splitReasoning, stripReasoningMarkers, holdPartialTail} from '../web/message-reasoning-split.js';
const fixtures=JSON.parse(readFileSync(new URL('./reasoning-split-fixtures.json',import.meta.url),'utf8'));
for (const fixture of fixtures) {
  const split=splitReasoning(fixture.input,fixture.prefilled,true,null);
  assert.equal(split.answer,fixture.answer,fixture.name);
  assert.equal(split.reasoning??null,fixture.reasoning,fixture.name);
}
assert.equal(stripReasoningMarkers('Fine.</think>'),'Fine.');
assert.equal(stripReasoningMarkers('```\n</think>\n```'),'```\n</think>\n```');
assert.equal(holdPartialTail('Ora eseguo </thi'),'Ora eseguo ');
assert.equal(holdPartialTail('Ora <tool_ca'),'Ora ');
assert.equal(holdPartialTail('Usa `<tool_ca`'),'Usa `<tool_ca`');
assert.equal(holdPartialTail('x <b'),'x <b');
// Orphan protocol tags never reach the visible answer; code keeps them; a streaming partial tag is still held.
assert.equal(splitReasoning('Fatto.\n</tool_call>',false,true,null).answer,'Fatto.');
assert.equal(splitReasoning('<think>ragiono</think>Fatto.</tool_call>',false,true,null).answer,'Fatto.');
assert.equal(splitReasoning('Risposta <tool_call>',false,true,null).answer,'Risposta');
assert.equal(stripReasoningMarkers('Done.<|im_end|>'),'Done.');
assert.equal(stripReasoningMarkers('Usa `</tool_call>` qui.'),'Usa `</tool_call>` qui.');
assert.equal(holdPartialTail('Fatto. </tool_ca'),'Fatto. ');
console.log(`Reasoning split checks passed: ${fixtures.length} shared fixtures, orphan removal, partial tail hold`);
