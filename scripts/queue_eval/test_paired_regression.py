"""Check exposure and labels independently of JVM scoring."""
from collections import Counter, defaultdict
import unittest
import counter_check as study
import mixed_regression as mixed
import paired_regression as pairs


class PairPlan(unittest.TestCase):
    def test_retry_control_rejects_identical_regressions_without_historical_runners(self):
        case = ('roles', 's086_a753_pos_call_presto', 'A753')
        reference = dict(result='REVIEW', path='queue_retry', retried=True)
        mixed.verify_retry_control(*case, reference, reference)
        for changed in (dict(result='MISS', path='none', retried=True),
                        dict(reference, retried=False), dict(reference, path='dialect')):
            for prior, live in [(changed, changed), (reference, changed), (changed, reference)]:
                with self.assertRaisesRegex(ValueError, 'A753'):
                    mixed.verify_retry_control(*case, prior, live)

    def test_crossed_targets_preserve_every_published_label(self):
        groups = Counter()
        counters = Counter()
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
                        counters['bare' if target.isdigit() else 'letter'] += 1
                        self.assertNotEqual(key[-1], target[0])
                    elif kind == 'turn_to_letter':
                        self.assertTrue(key.endswith('_turn') and target[0].isalpha())
                    else:
                        self.assertTrue(target.isdigit())
                        if kind == 'bare_to_bare':
                            self.assertTrue(key.endswith('_bare'))
                        elif kind == 'ordinal_to_bare':
                            self.assertTrue(key.endswith('_ordinal'))
                        else:
                            self.assertEqual(kind, 'letter_to_bare')
                            self.assertIn(key[-1], study.LETTERS)
                            self.assertIn(key.split('_')[2], (*study.LETTERS, 'go'))
                else:
                    seen.add((key, target, kind))
            self.assertEqual(published, seen)
            self.assertEqual(set(targets), {key for key, _, _ in study.plan(group)})
            for key in targets:
                self.assertEqual(targets[key], {prefix + key.split('_')[1] for prefix in ('A','B','D','H','')})
        self.assertEqual(counters, {'bare': 128, 'letter': 384})
        self.assertEqual(groups, pairs.EXTRA)
        self.assertEqual(sum(groups[k] for k in pairs.NEGATIVE[:3]), 416)
        self.assertEqual(groups['other_counter'], 512)
        self.assertEqual(sum(groups.values()), 968)

    def test_unknown_decisions_cannot_disappear_from_the_denominator(self):
        with self.assertRaisesRegex(ValueError, 'Unknown decision'):
            pairs.totals([{'audio': {'result': 'UNKNOWN'}}], 'audio')
