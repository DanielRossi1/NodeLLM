"""Inspect GGUF metadata/tensor descriptors without loading weights or third-party packages."""
import argparse
from collections import Counter
import json
from pathlib import Path
import struct

FORMATS = {0: 'B', 1: 'b', 2: 'H', 3: 'h', 4: 'I', 5: 'i', 6: 'f', 7: '?', 10: 'Q', 11: 'q', 12: 'd'}


def inspect(path: Path):
    with path.open('rb') as stream:
        def read(size):
            data = stream.read(size)
            if len(data) != size:
                raise ValueError('Truncated GGUF metadata')
            return data

        def number(kind):
            return struct.unpack('<' + kind, read(struct.calcsize(kind)))[0]

        def string(retain=True):
            size = number('Q')
            if size > 16 * 1024 * 1024:
                raise ValueError('Excessive GGUF string')
            data = read(size)
            return data.decode('utf-8') if retain else None

        def value(kind, retain=True):
            if kind == 8:
                return string(retain)
            if kind == 9:
                element, count = number('I'), number('Q')
                if count > 2_000_000:
                    raise ValueError('Excessive GGUF array')
                if element in FORMATS and not retain:
                    read(count * struct.calcsize(FORMATS[element]))
                else:
                    for _ in range(count):
                        value(element, False)
                return {'elementType': element, 'count': count}
            if kind not in FORMATS:
                raise ValueError(f'Unknown GGUF metadata type {kind}')
            return number(FORMATS[kind])

        if read(4) != b'GGUF' or number('I') != 3:
            raise ValueError('Expected GGUF version 3')
        tensor_count, metadata_count = number('Q'), number('Q')
        if tensor_count > 100_000 or metadata_count > 100_000:
            raise ValueError('Excessive GGUF descriptor count')
        metadata = {}
        for _ in range(metadata_count):
            name, kind = string(), number('I')
            metadata[name] = value(kind, name not in {'tokenizer.ggml.tokens', 'tokenizer.ggml.merges', 'tokenizer.ggml.scores', 'tokenizer.ggml.token_type'})
        tensors = []
        for _ in range(tensor_count):
            name, rank = string(), number('I')
            if rank not in range(1, 5):
                raise ValueError('Invalid tensor rank')
            shape = [number('Q') for _ in range(rank)]
            dtype, offset = number('I'), number('Q')
            if not all(shape) or offset >= path.stat().st_size:
                raise ValueError('Invalid tensor descriptor')
            tensors.append({'name': name, 'shape': shape, 'ggmlType': dtype})
        selected = metadata
        return {'bytes': path.stat().st_size, 'metadata': selected, 'tensorCount': len(tensors),
                'tensorTypes': dict(Counter(t['ggmlType'] for t in tensors)), 'tensorShapes': tensors}


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('model', type=Path)
    print(json.dumps(inspect(parser.parse_args().model), indent=2, ensure_ascii=False))
