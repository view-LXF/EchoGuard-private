"""Compare strict mixed-prefix delivery with the published role-evidence rules.

Both rules get identical target-independent synthetic transcripts. No recognizer
is invoked. Each pair gets its own target. The unit is not a new recording.
"""
from collections import Counter
import hashlib
import json
import os
from pathlib import Path

import counter_check as study
import delivery
from paired_regression import matrix, NEGATIVE, EXTRA, totals, verify_matrix
from report import check, read, indexed
from score import evaluate, replay


def key(row):
    return row['id'], row['target'], row['kind']


def describe(label, pairs, arm):
    before, after = zip(*pairs, strict=True)
    values = Counter((a[arm]['result'], b[arm]['result']) for a, b in pairs)
    print(label, arm, len(pairs), totals(before, arm), '->', totals(after, arm),
          'changes', {a + '>' + b: n for (a, b), n in sorted(values.items()) if a != b})


def fingerprint(rows):
    return hashlib.sha256(json.dumps(rows, sort_keys=True, separators=(',', ':')).encode()).hexdigest()


ACCEPTED = '46da6b4a97c8fbaad9e0be784fb73f04452499c9cf9b41061850d69d7b1d99ec'
REJECTED = 'e783215b8e4930241b64f494e828b75f5de72a442bc2c98abcda63e63ecb056c'


def compare_versions(folder, group, assignments, current, history):
    versions = []
    for ref in history:
        rows = study.calculate(study.DATA/group, group, folder/ref, assignments=assignments, live=True)['rows']
        history[ref].extend(rows)
        versions.append(rows)
    for old, rejected, live in zip(*versions, current, strict=True):
        check(key(old) == key(rejected) == key(live), 'Unpaired historic comparison')
        for arm in ('text', 'audio'):
            if old[arm] == rejected[arm] == live[arm]:
                continue
            print('Three-way', group, *key(old), arm, '8000abe', old[arm], 'ffaf396', rejected[arm], 'live', live[arm])


def compare_matrix():
    folder = os.environ.get('QUEUE_COMPARISONS')
    if os.environ.get('GITHUB_ACTIONS') == 'true':
        check(folder, 'CI needs both independently compiled historical classpaths')
    history = {'8000abe': [], 'ffaf396': []}
    baseline = verify_matrix()
    pairs = []
    for group in study.SIZES:
        assignments = list(matrix(group))
        old = baseline[group]
        new = study.calculate(study.DATA/group, group, assignments=assignments, live=True)
        if folder:
            compare_versions(Path(folder), group, assignments, new['rows'], history)
        for arm in ('text', 'audio'):
            study.validate_decisions(new['rows'], arm)
        for before, after in zip(old['rows'], new['rows'], strict=True):
            check(key(before) == key(after), 'Unpaired live trial')
            if not before['target'].isdigit():
                check(before == after, 'Letter changed: ' + before['id'])
            pairs.append((before, after))
    for kind in (*EXTRA, 'turn'):
        part = [(a, b) for a, b in pairs if a['kind'] == kind]
        for arm in ('text', 'audio'):
            describe(kind, part, arm)
        if kind in ('turn', 'bare_to_bare'):
            changed = [(a['id'], arm, a[arm], b[arm]) for a, b in part
                       for arm in ('text', 'audio') if a[arm] != b[arm]]
            check(not changed, f'Changed true numeric call in {kind}: {changed!r}')
        if kind == 'ordinal_to_bare':
            check(all(b['audio']['result'] != 'AUTO' and b['text']['result'] != 'AUTO' for _, b in part),
                  'Ambiguous ordinal woke the user')
        if kind == 'letter_to_bare':
            check(len(part) == 104 and totals([a for a, _ in part], 'audio') == (18, 44, 42),
                  'Mixed control baseline changed')
            check(sum(b['audio']['result'] == 'REVIEW' for _, b in part) <= 30,
                  'More cross-ticket reviews than c072f17')
            check(all(a['audio']['result'] != 'MISS' or b['audio']['result'] == 'MISS' for a, b in part),
                  'Previously quiet cross-ticket listener alerted')
        if kind in NEGATIVE:
            check(not any(row['text']['result'] != 'MISS' for _, row in part),
                  'Clear wrong target passed: ' + kind)
            check(not any(row['audio']['result'] == 'AUTO' for _, row in part),
                  'Cross-ticket automatic alert: ' + kind)
    current = [after for _, after in pairs]
    # Freeze the exact 8000abe rows, not just the total numbers of errors. This
    # includes target, kind, decision, path and retry flag in both arms.
    digest = fingerprint(current)
    print('Live matrix digest', digest)
    for before, after in pairs:
        if before['kind'] == 'letter_to_bare' and after['audio']['result'] == 'REVIEW':
            print('residual same-suffix review', before['id'], before['audio']['result'], after['audio']['path'])
    if folder:
        for name, expected in (('8000abe', ACCEPTED), ('ffaf396', REJECTED)):
            rows = history[name]
            print('Historical matrix', name, len(rows), fingerprint(rows))
            check(len(rows) == 1460 and fingerprint(rows) == expected, 'Could not reproduce ' + name)
        changes = []
        for old, rejected in zip(history['8000abe'], history['ffaf396'], strict=True):
            if old == rejected:
                continue
            check(dict(old, audio=dict(old['audio'], retried=True)) == rejected and
                  old['audio']['result'] == 'MISS' and old['audio']['retried'] is False,
                  'Historical change outside retry flag: ' + old['id'])
            changes.append((old['id'], old['target'], old['audio']['path']))
        check(sorted(changes) == [('v1_32_A', '32', 'incomplete'), ('v1_356_A', '356', 'incomplete'),
                                  ('v1_356_H', '356', 'none')], 'Changed historical retry samples')
    check(digest == ACCEPTED,
          'Mixed comparison differs from 8000abe. Inspect per-target decisions before accepting any change.')


def verify_retry_control(name, clip, target, prior, live):
    # Both paths can regress in the same way even when the comparison
    # revisions are not present. Keep this control independent of the runners.
    if (name, clip, target) == ('roles', 's086_a753_pos_call_presto', 'A753'):
        expected = dict(result='REVIEW', path='queue_retry', retried=True)
        check(prior == live == expected, f'Changed A753 retry control: {prior!r}, {live!r}')


def compare_other_studies():
    proc = replay.kotlin()
    folder = os.environ.get('QUEUE_COMPARISONS')
    versions = {}
    try:
        if folder:
            for ref in ('8000abe', 'ffaf396'):
                versions[ref] = replay.kotlin(Path(folder)/ref)
        vocab = proc.stdout.readline().strip().split('\t')
        for version in versions.values():
            check(version.stdout.readline().strip().split('\t') == vocab, 'Historical vocabulary changed')
        unexpected = []
        identifiers = []
        historical_changes = []
        # Freeze the actual 8000abe membership and labels, including negative trials.
        sizes = {'legacy': (77, 36), 'extra': (24, 32), 'holdout': (108, 216),
                 'restaurant': (96, 576), 'roles': (192, 384)}
        total = 0
        lost, worsened, downgraded = [], [], []
        for name, (source, scored) in delivery.STUDIES.items():
            data = read(delivery.DATA/(source+'.json'))
            check(data['vocabulary'] == vocab, 'Different vocabulary')
            obs = indexed(data['rows'])
            counts = Counter()
            trials = read(delivery.DATA/(scored+'.json'))['rows']
            positive = sum(t['positive'] for t in trials)
            check((positive, len(trials) - positive) == sizes[name], 'Unexpected class counts: ' + name)
            for trial in trials:
                identifiers.append((name, trial['id'], trial['target'], trial['positive']))
                target = trial['target']
                raw = obs[trial['id']]
                prior = evaluate(proc, raw, target, current=True)['guard']
                result = evaluate(proc, raw, target, live=True)['guard']
                verify_retry_control(name, trial['id'], target, prior, result)
                if versions:
                    accepted, rejected = (evaluate(p, raw, target, live=True)['guard'] for p in versions.values())
                    if accepted != rejected or result != accepted:
                        print('Other three-way', name, trial['id'], target,
                              '8000abe', accepted, 'ffaf396', rejected, 'live', result)
                    if accepted != rejected:
                        historical_changes.append((name, trial['id'], target, accepted, rejected))
                    if result != accepted:
                        unexpected.append((name, trial['id'], target, accepted, result))
                label = 'pos' if trial['positive'] else 'neg'
                counts[label, prior['result'], result['result']] += 1
                if prior != result:
                    print('changed external pair', name, trial['id'], target, label, prior, result)
                    known = (name, trial['id'], target, label) in {
                        ('legacy', 'ho_k_9207', '9207', 'pos'),
                        ('holdout', 'v1_13_positive_pcafe', '42', 'pos'),
                    }
                    if not (known and prior == {'result': 'AUTO', 'path': 'main', 'retried': False}
                            and result == {'result': 'REVIEW', 'path': 'dialect', 'retried': False}):
                        unexpected.append((name, trial['id'], target, prior, result))
                if trial['positive'] and prior['result'] != 'MISS':
                    if result['result'] == 'MISS':
                        lost.append(trial['id'])
                    elif prior['result'] == 'AUTO' and result['result'] == 'REVIEW':
                        downgraded.append(trial['id'])
                if not trial['positive'] and (prior['result'] == 'MISS' and result['result'] != 'MISS' or
                        prior['result'] != 'AUTO' and result['result'] == 'AUTO'):
                    worsened.append(trial['id'])
                total += 1
            print('Other suite', name, sorted(counts.items()))
        print('Other studies: lost', lost, 'worsened negatives', worsened, 'downgrades', downgraded)
        check(len(set(identifiers)) == 1741 and
              fingerprint(identifiers) == '5ab54c851e6e35fccc29ded91cab06abba24de5dea597e55dd610a626a2138b0',
              'Changed external targets, order or labels')
        if versions:
            check(historical_changes == [('roles', 's086_a753_pos_call_presto', 'A753',
                                          dict(result='REVIEW', path='queue_retry', retried=True),
                                          dict(result='MISS', path='none', retried=True))],
                  f'Unexpected ffaf396 regression: {historical_changes!r}')
        check(not unexpected, f'Changed external decisions: {unexpected!r}')
        check(not lost and not worsened, 'Delivery regression outside the mixed-prefix study')
        check(sorted(downgraded) == ['ho_k_9207', 'v1_13_positive_pcafe'], 'Changed downgrade set')
        check(total == 1741, 'Missing other studies')
        print('PASS 1741 additional script/target comparisons on fixed decodes')
    finally:
        for runner in (proc, *versions.values()):
            runner.stdin.close()
            runner.wait()
    check(all(p.returncode == 0 for p in (proc, *versions.values())), 'Kotlin scorer failed')


if __name__ == '__main__':
    compare_matrix()
    compare_other_studies()
