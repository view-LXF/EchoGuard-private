"""Contrast the rejected destination rule with the published and live turn decisions.

The second class path is supplied only by CI. Its Kotlin sources are taken
verbatim from the failed revision, not simulated by editing the new matcher.
"""
import argparse
from pathlib import Path

import counter_check as study
from report import check, read


def compare(rejected_classes):
    changed = set()
    count = 0
    for group in study.SIZES:
        folder = study.DATA/group
        study.verify(folder, group, verbose=False)
        rows = [r for r in read(folder/'current.json')['rows'] if r['kind'] == 'turn']
        plan = [(r['id'], r['target'], 'turn') for r in rows]
        failed = study.calculate(folder, group, rejected_classes, assignments=plan, live=True)['rows']
        live = study.calculate(folder, group, assignments=plan, live=True)['rows']
        for base, bad, now in zip(rows, failed, live, strict=True):
            count += 1
            check(base == now, 'Turn not fully restored: ' + now['id'])
            check(dict(bad, audio=base['audio']) == base, 'Changed ideal text or order')
            if base['audio'] == bad['audio']:
                continue
            changed.add(base['id'])
            print('turn regression', base['id'], 'published', base['audio'],
                  'c8b9ef1', bad['audio'], 'fixed', now['audio'])
            check(base['audio'] == dict(result='REVIEW', path='dialect', retried=False),
                  'Unexpected original review')
            check(bad['audio']['result'] == 'MISS', 'Only metadata changed')
    check(count == 20 and changed == {'v1_32_turn', 'v1_71_turn', 'v1_79_turn', 'v1_356_turn'},
          'Unexplained historical difference')
    print('PASS all 20 turn rows restored, including paths, retries and ideal text')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('rejected_classes', type=Path)
    compare(parser.parse_args().rejected_classes)
