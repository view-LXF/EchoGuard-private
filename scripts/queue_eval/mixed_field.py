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


# Keep the assignment independent of the file being filled in. A participant
# can edit the original template in place, including its header or row order.
HEADER = ['序号', '播报编号', '监听目标', '回放顺序', 'A结果', 'B结果']
PLANS = {
    'android': (
        ('M03', '349', 'AB'), ('M07', '67', 'BA'), ('M12', '349', 'BA'), ('M04', '67', 'AB'),
        ('M08', '349', 'AB'), ('M09', '67', 'BA'), ('M11', '67', 'AB'), ('M10', '349', 'BA'),
        ('M01', '67', 'BA'), ('M02', '349', 'AB'), ('M06', '349', 'BA'), ('M05', '67', 'AB'),
        ('M11', 'D67', 'BA'), ('M08', 'H349', 'BA'), ('M05', 'A67', 'BA'), ('M01', 'H67', 'AB'),
        ('M06', 'D349', 'AB'), ('M09', 'B67', 'AB'), ('M03', 'B349', 'BA'), ('M12', 'A349', 'AB'),
    ),
    'windows': (
        ('W03', 'H15', 'BA'), ('W02', 'E47', 'AB'), ('W07', 'B205', 'BA'),
        ('W08', 'E47', 'AB'), ('W09', 'B205', 'BA'), ('W05', 'H15', 'AB'),
        ('W01', 'B205', 'AB'), ('W04', 'B205', 'BA'), ('W06', 'E47', 'AB'),
    ),
}



def table(path):
    with path.open(encoding='utf-8-sig', newline='') as f:
        try:
            return list(csv.reader(f, strict=True))
        except csv.Error as exc:
            raise ValueError('CSV 格式错误，请检查引号和行尾') from exc


def category(clip, target):
    spoken = SPOKEN[clip]
    if spoken.startswith('第'):
        return '序数对照'
    if spoken != target:
        return '不同排号'
    return '字母真号' if target[0].isalpha() else '纯数字真号'


def score(platform, path):
    if platform not in PLANS:
        raise ValueError('平台应为 android 或 windows')
    expected = PLANS[platform]
    actual = table(path)
    if len(actual) != len(expected) + 1 or actual[0] != HEADER:
        raise ValueError('请使用相应平台的完整原表，不要增删行列')
    groups = {}
    for i, (plan, row) in enumerate(zip(expected, actual[1:], strict=True), 1):
        if len(row) != len(HEADER) or row[:4] != [str(i), *plan]:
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
