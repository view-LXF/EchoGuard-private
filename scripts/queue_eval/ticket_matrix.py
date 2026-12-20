"""Score a fixed cross-platform grid. No audio, task-conditioned recognition or device."""
import hashlib
import subprocess
import sys
from collections import Counter
from itertools import product


def cases():
    prefixes = ('', 'A', 'B', 'D', 'H')
    for number in range(10, 100):
        targets = [p + z + str(number) for p, z in product(prefixes, ('', '0'))]
        for i, ticket in enumerate(targets):
            other = targets[(i + 2) % len(targets)]
            phrases = (
                ('customer', f'请{ticket}号顾客取餐', ticket),
                ('destination', f'请{ticket}号顾客到{other}号窗口取餐', ticket),
                ('window', f'请到{ticket}号取餐窗口', None),
                ('correction', f'请{other}号顾客，更正为{ticket}号顾客取餐', ticket),
            )
            for kind, phrase, called in phrases:
                for target in targets:
                    yield kind, phrase, target, 'AUTO' if target == called else 'MISS'


def run(label, command):
    rows = list(cases())
    if len(rows) != 36000 or len(set(rows)) != 36000 or sum(r[3] == 'AUTO' for r in rows) != 2700:
        raise ValueError('Wrong number of unique cases or positives')
    stream = ''.join(f'{text}\t{target}\n' for _, text, target, _ in rows)
    digest = hashlib.sha256(stream.encode()).hexdigest()
    if digest != 'bc4699b44b8b8e44a6b390c122cadee3f1c41cc990c50ea0ca4efedf375a2b6e':
        raise ValueError('Grid input changed')
    verdicts = subprocess.run(command, input=stream, encoding='utf-8', stdout=subprocess.PIPE,
                              check=True, timeout=105).stdout.splitlines()
    counters = Counter()
    failures = []
    examples = set()
    for (kind, text, target, expected), result in zip(rows, verdicts, strict=True):
        if result not in ('AUTO', 'REVIEW', 'MISS'):
            raise ValueError('Unknown result ' + result)
        counters[kind, expected, result] += 1
        if result != expected:
            failures.append((text, target, expected, result))
            key = kind, expected, result
            if key not in examples:
                print('Example', label, kind, text, target, expected, 'got', result)
                examples.add(key)
    for key, count in sorted(counters.items()):
        print(label, *key, count)
    print('Grid', label, len(rows), 'mismatches', len(failures), 'input', digest, flush=True)
    expected = {'android-8000abe': (900, 180), 'windows-8000abe': (900, 0),
                'android-current': (0, 0), 'windows-current': (0, 0)}
    errors = (counters['correction', 'MISS', 'AUTO'], counters['correction', 'AUTO', 'MISS'])
    if errors != expected[label] or sum(errors) != len(failures):
        raise AssertionError(f'{label} first mismatches: {failures[:5]}')


if __name__ == '__main__':
    run(sys.argv[1], sys.argv[2:])
