// phone log (22:44:37, qwen-xml-v1, length 438): a SHORT turn whose visible answer carried an unexecuted call. The web split
// must show only the prose before the call, as the gateway's ProtocolMarkers.withoutUnexecutedCall does. The raw text is the logged excerpt.
import assert from 'node:assert/strict';
import {splitReasoning,stripReasoningMarkers} from '../web/message-reasoning-split.js';
const logged = "Run the tests:\n\n```python\nimport unittest\nfrom utils import somma\n\nclass TestSomma(unittest.TestCase):\n    def test_suma(self):\n        self.assertEqual(somma([1, 2, 3]), 6)\n        self.assertEqual(somma([5, 5, 5]), 15)\n        self.assertEqual(somma([]), 0)\n        self.assertEqual(somma([-1, -2, -3]), -6)\n</parameter>\n<parameter=language>\npython\n</parameter>\n<parameter=path>\ntests/test_somma.py\n</parameter>\n</function>\n</tool_call>";
const answer = splitReasoning(logged, false, true, 'STOP').answer;
assert.equal(answer, 'Run the tests:', 'only the prose before the unexecuted call is shown');
for (const leak of ['</parameter>', '<parameter', '</function>', '</tool_call>', 'python', 'tests/test_somma.py', '```'])
  assert.equal(answer.includes(leak), false, `no call text is shown: ${leak}`);
assert.equal(splitReasoning('Ciao, come va?', false, true, 'STOP').answer, 'Ciao, come va?', 'plain prose is unchanged');
const example = 'Esempio:\n```xml\n<function name="x"></function>\n```\nFine.';
assert.equal(splitReasoning(example, false, true, 'STOP').answer, example, 'a closed fence keeps its markup as content');
assert.equal(splitReasoning('Fatto.\n<tool_call>\n<function=code.run>', false, true, 'STOP').answer, 'Fatto.', 'an opened call is cut');
assert.equal(stripReasoningMarkers('Usa `</parameter>` qui.'), 'Usa `</parameter>` qui.', 'inline code keeps the markup');
console.log('Unexecuted call (web) checks passed: the logged refused call shows only its prose');
