"""Regression: render budgets (native/patches/jinja-budget-*.patch) fail with a named error, never hang."""


def budget_cases():
    """Pairs (payload, {'error': needle}) for templates that loop, expand a huge range, or double a string."""
    limits = [("{% set ns = namespace(n=0) %}{% for i in range(100000) %}{% set ns.n = ns.n + 1 %}{% endfor %}{{ ns.n }}", 'execution budget'),
              ("{% for i in range(10000000) %}x{% endfor %}", 'too many items'),
              ("{% set s = 'a' %}{% for i in range(30) %}{% set s = s + s %}{% endfor %}{{ s }}", 'too much output')]
    return [(dict(template=template, messages=[{'role': 'user', 'content': 'Ciao'}], thinking=True, bos='', eos='',
                  addBos=False, addEos=False), {'error': needle}) for template, needle in limits]
