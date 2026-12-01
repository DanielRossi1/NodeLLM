"""Prefix invariance on the pinned MiniCPM5 templates: a warm-up and a SHORT or STANDARD turn that share one signature must
render the same system prefix, and the reasoning switch may change only the generation suffix.

Renders the real NativePrompt output (gateway/src/test/kotlin/nodellm/android/PrefixInvarianceDump.kt) with the Jinja
templates of native/template-tests/fixtures/minicpm5-*.json. String-level proof: token equality is not measured here.
Usage: python3 tools/prefix_invariance_checks.py <runtime_classpath>
"""
import base64
import json
import subprocess
import sys
from pathlib import Path

import jinja2

ROOT = Path(__file__).resolve().parents[1]
GENERATION_OPEN = '<|im_start|>assistant\n'
THINK_EMPTY = '<think>\n\n</think>\n\n'
THINK_OPEN = '<think>\n'


def dump_scenarios(classpath):
    output = subprocess.run(['java', '-cp', classpath, 'nodellm.android.PrefixInvarianceDumpKt'],
                            capture_output=True, text=True, check=True).stdout
    scenarios = {}
    for line in output.splitlines():
        if not line.strip():
            continue
        name, thinking, roles, contents, tools = line.split('\t')
        decode = lambda field: base64.b64decode(field).decode('utf-8')
        scenarios[name] = dict(thinking=thinking == 'true', roles=[decode(r) for r in roles.split(' ')],
                               contents=[decode(c) for c in contents.split(' ')], tools=json.loads(decode(tools)))
    assert set(scenarios) == {'warm', 'short', 'standard'}, f'unexpected scenarios: {sorted(scenarios)}'
    assert scenarios['short']['contents'][-1] == 'Ciao', 'a SHORT turn must reach the model unchanged, with no tail'
    return scenarios


def common_length(a, b):
    count = 0
    for x, y in zip(a, b):
        if x != y:
            break
        count += 1
    return count


def check_fixture(path, scenarios):
    fixture = json.loads(path.read_text(encoding='utf-8'))
    environment = jinja2.Environment()
    environment.filters['tojson'] = lambda value, **kwargs: json.dumps(value, **kwargs)
    template = environment.from_string(fixture['template'])

    def render(roles, contents, tools, thinking):
        options = dict(messages=[{'role': r, 'content': c} for r, c in zip(roles, contents)],
                       add_generation_prompt=True, bos_token='', eos_token='')
        if tools:
            options['tools'] = tools
        options['enable_thinking'] = thinking  # same explicit switch as native/prompt-template.cpp
        return template.render(**options)

    full, system = {}, {}
    for name, s in scenarios.items():
        full[name] = render(s['roles'], s['contents'], s['tools'], s['thinking'])
        system[name] = render(['system'], [s['contents'][0]], s['tools'], s['thinking'])
    # The system part ends where the first turn starts; the boundary may include the turn's opening tag.
    system_part = system['warm'].split(GENERATION_OPEN)[0]
    for name in scenarios:
        boundary = common_length(system[name], full[name])
        assert boundary >= len(system_part), f'{path.name}/{name}: system-only render is not a prefix of the turn'
        assert system[name].split(GENERATION_OPEN)[0] == system_part, f'{path.name}/{name}: system bytes differ from warm-up'
        shared = common_length(full['warm'], full[name])
        assert shared >= len(system_part), f'{path.name}/{name}: shares {shared} chars with warm-up, needs {len(system_part)}'
    assert full['short'].endswith(GENERATION_OPEN + THINK_EMPTY), f'{path.name}: SHORT turn must prefill the empty think block'
    assert full['standard'].endswith(GENERATION_OPEN + THINK_OPEN), f'{path.name}: STANDARD turn must leave thinking open'
    # The warm-up text "Warm-up." is classified by its own turn: its suffix follows its own reasoning switch, not the SHORT one.
    warm_suffix = THINK_OPEN if scenarios['warm']['thinking'] else THINK_EMPTY
    assert full['warm'].endswith(GENERATION_OPEN + warm_suffix), f'{path.name}: warm-up must end with its own reasoning suffix'
    return len(system_part), common_length(system['short'], full['short'])


def main():
    scenarios = dump_scenarios(sys.argv[1])
    fixtures = sorted((ROOT / 'native/template-tests/fixtures').glob('minicpm5-*.json'))
    assert fixtures, 'MiniCPM5 fixtures are required'
    for path in fixtures:
        system_chars, boundary_chars = check_fixture(path, scenarios)
        print(f'{path.name}: system part {system_chars} chars, boundary {boundary_chars} chars; warm-up, SHORT and STANDARD share it')
    print('Prefix invariance checks passed: warm-up, SHORT and STANDARD turns share the system prefix; reasoning changes only the suffix')


if __name__ == '__main__':
    main()
