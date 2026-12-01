"""Regression: the app's thinking switch must reach the Qwen3.5 templates (native/prompt-template.cpp always sets enable_thinking)."""

OPEN_THINK = '<|im_start|>assistant\n<think>\n'
CLOSED_THINK = '<|im_start|>assistant\n<think>\n\n</think>\n\n'


def thinking_switch_cases(name, source):
    """Pairs (payload, check) for a Qwen3.5 template; other templates have no such cases."""
    if not name.startswith('qwen3.5'):
        return []
    user = [{'role': 'system', 'content': 'Sei utile.'}, {'role': 'user', 'content': 'Ciao'}]

    def think_open(data):
        assert data.get('error') is None, data
        assert data['prompt'].endswith(OPEN_THINK), data['prompt'][-80:]
        assert not data['prompt'].endswith(CLOSED_THINK), 'thinking=true must not prefill an empty closed think block'

    def think_closed(data):
        assert data.get('error') is None, data
        assert data['prompt'].endswith(CLOSED_THINK), data['prompt'][-80:]

    return [(dict(template=source, messages=user, thinking=thinking, bos='<BOS>', eos='<EOS>', addBos=False, addEos=False), check)
            for thinking, check in ((True, think_open), (False, think_closed))]
