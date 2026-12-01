"""Regression: edge whitespace of a message (trimmed by the Qwen3.5 and Bonsai templates) must not force the marker fallback."""

TOOL_CALL = '<tool_call>\n<function=read_file>\n<parameter=path>\nnotes.txt\n</parameter>\n</function>\n</tool_call>'
SCHEMA = [{'type': 'function', 'function': {'name': 'read_file', 'description': 'Read a file.',
          'parameters': {'type': 'object', 'properties': {'path': {'type': 'string'}}, 'required': ['path']}}}]


def edge_space_cases(source, render):
    """(payload, check) pairs: the native prompt equals the Jinja2 reference and is not rendered by the fallback."""
    system = {'role': 'system', 'content': 'Sei utile.'}
    conversations = [
        [system, {'role': 'user', 'content': 'Ciao\n\n'}],
        [system, {'role': 'user', 'content': '  Ciao'}],
        [system, {'role': 'user', 'content': 'leggi'}, {'role': 'assistant', 'content': TOOL_CALL}, {'role': 'tool', 'content': 'contenuto\n'}],
        [system, {'role': 'user', 'content': 'leggi'}, {'role': 'assistant', 'content': TOOL_CALL}, {'role': 'tool', 'content': '\ncontenuto'}],
        [system, {'role': 'user', 'content': 'leggi'}, {'role': 'assistant', 'content': TOOL_CALL}, {'role': 'tool', 'content': 'ok'},
         {'role': 'user', 'content': 'grazie\n'}],
    ]
    cases = []
    for messages in conversations:
        expected = render(messages=messages, tools=SCHEMA, bos_token='<BOS>', eos_token='<EOS>', add_generation_prompt=True).removeprefix('<BOS>')
        payload = dict(template=source, messages=messages, tools=SCHEMA, thinking=True, bos='<BOS>', eos='<EOS>', addBos=True, addEos=False)

        def check(data, expected=expected):
            assert data.get('error') is None, data
            assert data['prompt'] == expected, {'expected': expected, 'actual': data['prompt']}
            assert data['fallback'] is False, 'edge whitespace must not force the marker fallback'
            assert ''.join(piece['text'] for piece in data['pieces']) == data['prompt'], 'segments must rebuild the prompt'
        cases.append((payload, check))
    return cases
