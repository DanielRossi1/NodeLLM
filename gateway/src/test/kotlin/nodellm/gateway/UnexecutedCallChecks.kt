package nodellm.gateway

/** phone log (22:44:37, qwen-xml-v1, length 438): a SHORT turn whose answer carried an unexecuted call. The call's markup,
 *  its arguments and the fence it opened must never be shown; the prose before it stays. The raw text is the logged excerpt verbatim. */
fun main() {
    val logged = """Run the tests:

```python
import unittest
from utils import somma

class TestSomma(unittest.TestCase):
    def test_suma(self):
        self.assertEqual(somma([1, 2, 3]), 6)
        self.assertEqual(somma([5, 5, 5]), 15)
        self.assertEqual(somma([]), 0)
        self.assertEqual(somma([-1, -2, -3]), -6)
</parameter>
<parameter=language>
python
</parameter>
<parameter=path>
tests/test_somma.py
</parameter>
</function>
</tool_call>"""
    val visible = ProtocolMarkers.withoutUnexecutedCall(logged)
    check(visible == "Run the tests:\n\n" + ProtocolMarkers.UNEXECUTED_NOTE) { "the logged call is cut before its markup: $visible" }
    val shown = ProtocolMarkers.strip(visible)
    for (leak in listOf("</parameter>", "<parameter", "</function>", "</tool_call>", "python", "tests/test_somma.py", "```")) {
        check(leak !in shown) { "no call text is shown: $leak" }
    }
    check(ProtocolMarkers.withoutUnexecutedCall("Ciao, come va?") == "Ciao, come va?") { "plain prose is unchanged" }
    val example = "Esempio:\n```xml\n<function name=\"x\"></function>\n```\nFine."
    check(ProtocolMarkers.withoutUnexecutedCall(example) == example) { "a closed fence keeps its markup as content" }
    check(ProtocolMarkers.withoutUnexecutedCall("Fatto.\n<tool_call>\n<function=code.run>") == "Fatto.\n\n" + ProtocolMarkers.UNEXECUTED_NOTE) { "an opened call is cut too" }
    println("Unexecuted call checks passed: the logged refused call shows only its prose and the note")
}
