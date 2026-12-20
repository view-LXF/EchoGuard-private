"""Validate a completed paired human trial sheet. Read CSV only, never audio or devices."""
from argparse import ArgumentParser
from collections import Counter
import csv
import json
from pathlib import Path


FORMS = Path(__file__).resolve().parents[2] / 'docs/experiments/mixed-queue/field'
SPOKEN = {
    'M01': 'H67', 'M02': '349', 'M03': 'B349', 'M04': '第67', 'M05': 'A67', 'M06': 'D349',
    'M07': '67', 'M08': 'H349', 'M09': 'B67', 'M10': '第349', 'M11': 'D67', 'M12': 'A349',
    'W01': 'B200', 'W02': 'E47', 'W03': 'A15', 'W04': '205', 'W05': 'H15',
    'W06': '17', 'W07': 'B205', 'W08': '147', 'W09': 'B2050',
}
OUTCOMES = ('自动', '核对', '无')


def table(path):
    with path.open(encoding='utf-8-sig', newline='') as f:
        return list(csv.reader(f))


def category(clip, target):
    spoken = SPOKEN[clip]
    if spoken.startswith('第'):
        return '序数对照'
    if spoken != target:
        return '不同排号'
    return '字母真号' if target[0].isalpha() else '纯数字真号'


def score(platform, path):
    expected = table(FORMS/(platform+'.csv'))
    actual = table(path)
    if len(actual) != len(expected) or actual[0] != expected[0]:
        raise ValueError('请使用相应平台的完整原表，不要增删行列')
    groups = {}
    for i, (plan, row) in enumerate(zip(expected[1:], actual[1:], strict=True), 1):
        if len(row) != 6 or plan[:4] != row[:4]:
            raise ValueError(f'第 {i} 项不符合原来的目标或顺序')
        _, clip, target, _, a, b = row
        if a not in OUTCOMES or b not in OUTCOMES:
            raise ValueError(f'第 {i} 项只接受自动、核对、无。缺测不能填无')
        group = groups.setdefault(category(clip, target), [])
        group.append((a, b))
    counts = {kind: {'配对数': len(pairs),
                     'A': dict(Counter(a for a, _ in pairs)), 'B': dict(Counter(b for _, b in pairs)),
                     '转移': dict(Counter(a+'→'+b for a, b in pairs))}
              for kind, pairs in groups.items()}
    return {'平台': platform, '播报编号数': len({row[1] for row in actual[1:]}),
            '配对数': len(actual)-1, '分组': counts}


if __name__ == '__main__':
    parser = ArgumentParser(description=__doc__)
    parser.add_argument('platform', choices=('android', 'windows'))
    parser.add_argument('sheet', type=Path)
    args = parser.parse_args()
    print(json.dumps(score(args.platform, args.sheet), ensure_ascii=False, indent=2))
