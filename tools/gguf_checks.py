"""Regression checks for bounded metadata inspection, including skipped vocabulary strings."""
from pathlib import Path
import struct
import tempfile
from gguf_info import inspect

ROOT = Path(__file__).resolve().parents[1]
(ROOT / 'build/tmp').mkdir(parents=True, exist_ok=True)
header = b'GGUF' + struct.pack('<IQQ', 3, 0, 1)
name = b'tokenizer.ggml.tokens'
key = struct.pack('<Q', len(name)) + name
array = struct.pack('<IIQ', 9, 8, 1)

with tempfile.TemporaryDirectory(dir=ROOT / 'build/tmp') as directory:
    model = Path(directory) / 'metadata.gguf'
    model.write_bytes(header + key + array + struct.pack('<Q', 1) + b'\xff')
    assert inspect(model)['metadata']['tokenizer.ggml.tokens']['count'] == 1
    for content in (
        header + key + array + struct.pack('<Q', 17 * 1024 * 1024),
        header + key + array + struct.pack('<Q', 4) + b'a',
        header + key + struct.pack('<IIQ', 9, 8, 2_000_001),
        b'GGUF' + struct.pack('<IQQ', 3, 100_001, 0),
    ):
        model.write_bytes(content)
        try:
            inspect(model)
        except ValueError:
            pass
        else:
            raise AssertionError('Invalid/excessive metadata accepted')
print('GGUF checks passed: skipped raw strings, bounded strings/arrays/descriptors, truncation')
