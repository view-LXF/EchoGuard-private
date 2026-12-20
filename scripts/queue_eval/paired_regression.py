"""Replay every frozen call against A/B/D/H and bare digits without another ASR run.

Keep the published assignments separate. New controls are exploratory and reuse
the same clips. A correct ordinal-to-bare interpretation is not prespecified.
"""
from collections import Counter
import hashlib
import json

import counter_check as study
from report import check, read


EXTRA = {'other_letter': 232, 'letter_to_bare': 104, 'turn_to_letter': 80,
         'other_counter': 512, 'bare_to_bare': 20, 'ordinal_to_bare': 20}
NEGATIVE = ('other_letter', 'letter_to_bare', 'turn_to_letter', 'other_counter')


def matrix(group):
    published = {(key, target): kind for key, target, kind in study.trials(group)}
    for key, _, _ in study.plan(group):
        parts = key.split('_')
        suffix, role = parts[1], parts[2]
        for prefix in (*study.LETTERS, ''):
            target = prefix + suffix
            if (key, target) in published:
                yield key, target, published[key, target]
                continue
            if role in ('desk', 'service'):
                kind = 'other_counter'
            elif role in ('bare', 'ordinal'):
                check(not prefix, 'Missing published control')
                kind = role + '_to_bare'
            elif role == 'turn':
                check(prefix, 'Missing turn')
                kind = 'turn_to_letter'
            else:
                check(role == 'go' or role in study.LETTERS, 'Unknown call')
                check(parts[-1] != prefix, 'Missing positive')
                kind = 'other_letter' if prefix else 'letter_to_bare'
            yield key, target, kind


def totals(rows, arm):
    values = Counter(row[arm]['result'] for row in rows)
    result = tuple(values[k] for k in ('AUTO', 'REVIEW', 'MISS'))
    check(sum(result) == len(rows), 'Unknown decision')
    return result


def verify_matrix():
    total = []
    baseline = {}
    print('Outcomes are listed as AUTO / REVIEW / MISS. Frozen synthetic decodes only.')
    for group, (clips, size) in study.SIZES.items():
        folder = study.DATA/group
        study.verify(folder, group, verbose=False)
        assignments = list(matrix(group))
        check(len(assignments) == len({(k, t) for k, t, _ in assignments}) == clips * 5,
              'Duplicate or missing target')
        calculated = study.calculate(folder, group, assignments=assignments)
        baseline[group] = calculated
        actual = {(r['id'], r['target']): r for r in calculated['rows']}
        archived = read(folder/'current.json')
        matched = [actual[r['id'], r['target']] for r in archived['rows']]
        check(len(matched) == size and dict(calculated, rows=matched) == archived,
              'Published row, path or retry changed in ' + group)
        print(f'PASS {group} {size} published pairs, both text and audio decisions identical')
        total.extend(r for r in actual.values() if r['kind'] in EXTRA)
        if group == 'challenge':
            calls = [r for r in matched if r['kind'] in ('call', 'go')]
            old = [r for r in read(folder/'bd7644a.json')['rows'] if r['kind'] in ('call', 'go')]
            check(len(calls) == 48, 'Missing letter calls')
            for prior, now in zip(old, calls, strict=True):
                check((prior['id'], prior['target'], prior['kind'], prior['audio']) ==
                      (now['id'], now['target'], now['kind'], now['audio']),
                      'Decoded letter decision diverged from baseline ' + now['id'])
                # The clean "go to the counter" scripts improved. Actual decoded calls did not.
                if now['kind'] == 'go':
                    check((prior['text']['result'], now['text']['result']) == ('REVIEW', 'AUTO'),
                          'Unexpected clean go transition')
                else:
                    check(prior['text'] == now['text'], 'Unexpected clean call transition')
            check(totals(calls, 'audio') == (2, 16, 30), 'Letter results changed')
            for letter in study.LETTERS:
                subset = [r for r in calls if r['target'].startswith(letter)]
                print('challenge letter', letter, totals(subset, 'audio'))
    check(Counter(r['kind'] for r in total) == EXTRA, 'Wrong exploratory test coverage')
    for kind in EXTRA:
        part = [r for r in total if r['kind'] == kind]
        for arm in ('text', 'audio'):
            study.validate_decisions(part, arm)
        print(kind, len(part), 'script', totals(part, 'text'), 'decoded', totals(part, 'audio'))
        if kind in NEGATIVE:
            for r in part:
                if any(r[arm]['result'] != 'MISS' for arm in ('text', 'audio')):
                    print('control alert', r['id'], r['target'], r['text']['result'], r['audio']['result'])
    sha = hashlib.sha256(json.dumps(total, sort_keys=True, separators=(',', ':')).encode()).hexdigest()
    check(sha == '935fe804a9aa96724a4bed61e968ede1beab0433e7ce7c8f9c044b8af3a469f9',
          'Exploratory baseline changed since 66d1e13')
    print('Additional pair digest', sha)
    print('PASS 292 clips x 5 targets = 1460 pairs (492 published + 968 exploratory)')
    return baseline


if __name__ == '__main__':
    verify_matrix()
