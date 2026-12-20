"""Metadata-only validation. The dummy cells below are never participant results."""
from collections import Counter
import csv
from pathlib import Path
import tempfile
import unittest

import mixed_field as study


class MixedFieldTests(unittest.TestCase):
    def test_templates_are_unfilled_counterbalanced_and_distinct(self):
        for platform, clips, expected in [
                ('android', 12, {'字母真号': 8, '纯数字真号': 2, '不同排号': 8, '序数对照': 2}),
                ('windows', 9, {'字母真号': 3, '不同排号': 6})]:
            path = study.FORMS/(platform+'.csv')
            rows = study.table(path)[1:]
            self.assertEqual(len({r[1] for r in rows}), clips)
            self.assertEqual(len({(r[1], r[2]) for r in rows}), len(rows))
            self.assertEqual([int(r[0]) for r in rows], list(range(1, len(rows)+1)))
            self.assertEqual(Counter(study.category(r[1], r[2]) for r in rows), expected)
            for group in expected:
                orders = Counter(r[3] for r in rows if study.category(r[1], r[2]) == group)
                self.assertEqual(set(orders), {'AB', 'BA'})
                self.assertLessEqual(abs(orders['AB'] - orders['BA']), 1)
            self.assertTrue(all(r[-2:] == ['', ''] for r in rows))
            with self.assertRaises(ValueError):
                study.score(platform, path)
            if platform == 'android':
                for _, clip, target, *_ in rows:
                    self.assertEqual(''.join(filter(str.isdigit, study.SPOKEN[clip])),
                                     ''.join(filter(str.isdigit, target)))

    def test_refuse_reordered_incomplete_or_extra_fields_and_count_transitions(self):
        sheet = study.table(study.FORMS/'android.csv')
        for row in sheet[1:]:
            row[4:] = ['核对', '无']
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp)/'mock.csv'

            def evaluate(data):
                with path.open('w', newline='', encoding='utf8') as out:
                    csv.writer(out).writerows(data)
                return study.score('android', path)

            report = evaluate(sheet)
            self.assertEqual(report['配对数'], 20)
            self.assertEqual(report['分组']['不同排号']['转移'], {'核对→无': 8})
            for bad in (sheet[:-1], [sheet[0], *reversed(sheet[1:])],
                        [sheet[0], sheet[1] + ['extra'], *sheet[2:]],
                        [sheet[0], sheet[1][:-1] + [''], *sheet[2:]]):
                with self.assertRaises(ValueError):
                    evaluate(bad)
