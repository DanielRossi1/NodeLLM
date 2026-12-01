"""Regression: a Hermes JSON conversation (tools, previous call, tool result) renders a visible tool list, call and result."""

HERMES_FIXTURES = {'smollm3-3b.json', 'qwen3-0.6b.json'}
HERMES_SCHEMA = [{'type': 'function', 'function': {'name': 'web.search', 'description': 'Search the web.',
                 'parameters': {'type': 'object', 'properties': {'query': {'type': 'string'}}, 'required': ['query']}}}]
HERMES_CALL = '<tool_call>\n{"name": "web.search", "arguments": {"query": "meteo Roma"}}\n</tool_call>'
HERMES_RESULT = 'Roma: 18 gradi, sereno.'


def hermes_cases(file_name, source, render):
    """(payload, expected prompt) pairs for Hermes fixtures; the expected prompt is checked for the three visible parts."""
    if file_name not in HERMES_FIXTURES:
        return []
    messages = [{'role': 'system', 'content': 'Sei utile.'}, {'role': 'user', 'content': 'Che tempo fa a Roma?'},
                {'role': 'assistant', 'content': HERMES_CALL}, {'role': 'tool', 'content': HERMES_RESULT}]
    cases = []
    for thinking in (True, False):
        expected = render(messages=messages, tools=HERMES_SCHEMA, bos_token='<BOS>', eos_token='<EOS>',
                          add_generation_prompt=True, enable_thinking=thinking).removeprefix('<BOS>')
        header, turns = expected.split('<|im_start|>user', 1)
        assert 'web.search' in header, f'{file_name}: tool list missing from the system section'
        assert HERMES_CALL in turns, f'{file_name}: previous assistant call missing'
        assert HERMES_RESULT in turns, f'{file_name}: tool result missing'
        payload = dict(template=source, messages=messages, tools=HERMES_SCHEMA, thinking=thinking,
                       bos='<BOS>', eos='<EOS>', addBos=True, addEos=False)
        cases.append((payload, expected))
    return cases
