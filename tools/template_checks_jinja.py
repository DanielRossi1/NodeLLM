"""Jinja2 reference environment for the pinned templates: Hugging Face extensions the native renderer also supports."""
import datetime
import json

import jinja2
from jinja2.ext import Extension
from jinja2 import nodes


class GenerationTag(Extension):
    """{% generation %}...{% endgeneration %}: a marker for training masks; it renders its body unchanged."""
    tags = {'generation'}

    def parse(self, parser):
        lineno = next(parser.stream).lineno
        body = parser.parse_statements(['name:endgeneration'], drop_needle=True)
        return nodes.Scope(body, lineno=lineno)


def make_environment(raise_exception):
    environment = jinja2.Environment(extensions=[GenerationTag])
    # Hugging Face templates use json.dumps kwargs, unlike Jinja's HTML-oriented tojson.
    environment.filters['tojson'] = lambda value, **kwargs: json.dumps(value, **kwargs)
    environment.globals['raise_exception'] = raise_exception
    environment.globals['strftime_now'] = lambda fmt: datetime.datetime.now().strftime(fmt)
    return environment
