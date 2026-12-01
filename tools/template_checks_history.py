"""Regression cases: assistant history, reasoning removal and the sentinel fallback (native/prompt-template.cpp)."""
import copy

ZWSP = '​'
CALL = '<function name="code.execute"><param name="code">print(6 * 7)</param></function>'


def strip_reasoning(text):
    """Mirrors native/prompt-history.hpp: drop up to the last closing tag, leading newlines, then any remaining tag."""
    close = text.rfind('</think>')
    if close != -1:
        text = text[close + len('</think>'):].lstrip('\n')
    return text.replace('<think>', '').replace('</think>', '')


def policy(messages):
    return [dict(message, content=strip_reasoning(message['content'])) if message['role'] == 'assistant' else message
            for message in messages]


def tool_turns():
    first = [{'role': 'system', 'content': 'Sei utile.'}, {'role': 'user', 'content': 'Calcola 6*7 e 2*21.'},
             {'role': 'assistant', 'content': '<think>piano: uso lo strumento</think>' + CALL},
             {'role': 'tool', 'content': '{"output":"42","contentTrusted":false}'}]
    second = first + [{'role': 'assistant', 'content': '<think>ok</think>Il risultato è 42.'},
                      {'role': 'user', 'content': 'E il doppio di 42?'}]
    return first, second


def history_cases(reference, source, options):
    """Pairs (payload, expected) for one pinned template. [reference] renders with Jinja2 from the same source."""
    cases = []
    first, second = tool_turns()
    payload = lambda messages, **extra: dict(template=source, messages=messages, tools=[], thinking=True, bos='<BOS>',
                                             eos='<EOS>', addBos=True, addEos=False, **extra)
    whole_first = reference.render(messages=policy(first), bos_token='<BOS>', eos_token='<EOS>', add_generation_prompt=False, enable_thinking=True)
    expected_second = reference.render(messages=policy(second), bos_token='<BOS>', eos_token='<EOS>', add_generation_prompt=True, enable_thinking=True)
    expected_first = reference.render(messages=policy(first), bos_token='<BOS>', eos_token='<EOS>', add_generation_prompt=True, enable_thinking=True)

    def exact(expected):
        def check(data):
            assert data.get('error') is None, data
            assert data['prompt'] == expected.removeprefix('<BOS>'), {'expected': expected, 'actual': data['prompt']}
            assert not data['fallback'], 'tool history must segment without the fallback'
            assert ZWSP not in data['prompt'], 'assistant and tool-call text must never carry U+200B'
            assert ''.join(piece['text'] for piece in data['pieces']) == data['prompt']
        return check

    # Some templates (Bonsai) re-render earlier assistant turns once a newer user turn exists; the Jinja reference shows it,
    # so the byte-prefix property is asserted only where the template itself keeps it.
    prefix_stable = expected_second.startswith(whole_first)

    def stable_prefix(data):
        exact(expected_second)(data)
        cached = whole_first.removeprefix('<BOS>')
        assert not prefix_stable or data['prompt'].startswith(cached), 'the previous turn must stay a byte prefix for the cache'

    cases.append((payload(first), exact(expected_first)))
    cases.append((payload(second), stable_prefix))
    # The model's own text with control-like markers stays verbatim even when the template depends on content.
    shaped = ('{% for message in messages %}{% if \'<function\' in message.content %}[call]{% endif %}'
              '<{{ message.role }}>{{ message.content }}{% endfor %}')
    markers = {'userDefined': ['<think>', '</think>'], 'control': ['<|im_start|>', '<|im_end|>']}
    history = [{'role': 'system', 'content': 'Sei utile.'},
               {'role': 'user', 'content': 'Mostra <think>x</think> ora'},
               {'role': 'assistant', 'content': CALL + ' risposta'}]
    def fallback(data):
        assert data.get('error') is None, data
        assert data['fallback'], 'the shaped template must take the fallback'
        assert CALL + ' risposta' in data['prompt'], 'assistant tool-call text must not change in the fallback'
        assert ZWSP in data['prompt'], 'user text must be neutralized in the fallback'
    cases.append((dict(template=shaped, messages=history, thinking=True, bos='', eos='', addBos=False, addEos=False,
                       controls=markers), fallback))
    return cases
