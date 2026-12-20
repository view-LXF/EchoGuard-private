"""Check exposure and labels independently of JVM scoring."""
from collections import Counter, defaultdict
import unittest
import counter_check as study
import paired_regression as pairs


class PairPlan(unittest.TestCase):
    def test_crossed_targets_preserve_every_published_label(self):
        groups = Counter()
        for group in study.SIZES:
            targets = defaultdict(set)
            published = set(study.trials(group))
            seen = set()
            for key, target, kind in pairs.matrix(group):
                self.assertNotIn(target, targets[key])
                targets[key].add(target)
                if kind in pairs.EXTRA:
                    groups[kind] += 1
                    if kind == 'other_letter':
                        self.assertNotEqual(key[-1], target[0])
                        self.assertIn(target[0], study.LETTERS)
                    elif kind == 'other_counter':
                        self.assertIn(key.split('_')[2], ('desk', 'service'))
                        self.assertNotEqual(key[-1], target[0])
                    elif kind == 'turn_to_letter':
                        self.assertTrue(key.endswith('_turn') and target[0].isalpha())
                    else:
                        self.assertTrue(target.isdigit())
                else:
                    seen.add((key, target, kind))
            self.assertEqual(published, seen)
            self.assertEqual(set(targets), {key for key, _, _ in study.plan(group)})
            for key in targets:
                self.assertEqual(targets[key], {prefix + key.split('_')[1] for prefix in ('A','B','D','H','')})
        self.assertEqual(groups, pairs.EXTRA)
        self.assertEqual(sum(groups[k] for k in pairs.NEGATIVE[:3]), 416)
        self.assertEqual(groups['other_counter'], 512)
        self.assertEqual(sum(groups.values()), 968)
