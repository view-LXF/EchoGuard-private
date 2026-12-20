"""Exercise pairing with synthetic metadata only. No Windows runtime is required."""
import hashlib
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
import windows_pair as pair


def fixture(strict):
    rows = []
    for sample, kind in [('call','pos_clean'),('other','neg_confusion')]:
        outcome = 'REVIEW' if strict == (sample == 'call') else 'MISS'
        rows.append(dict(id=sample, kind=kind, voice='example', dataset='small',
                         target='A38' if sample=='call' else 'B38', snr_db=999,
                         audio_file='same.wav', audio_sha256='a'*64, primary_transcript=sample,
                         S3='MISS', S4=outcome, instant_wake_count=0, review_path='dialect',
                         review_deadline_ms=6000, review_decode_ms=4200 if outcome=='REVIEW' else 6001))
    return dict(samples=rows, sample_count=2, pipeline=dict(strict_queue=strict, review_budget_ms=6000,
                                                           review_order='noise_then_dialect'),
                overall={key:{pair.FINAL:pair.distribution([row])}
                         for key,row in zip(('ALL_POSITIVE','ALL_NEGATIVE'),rows)},
                by_dataset={'small':{pair.FINAL:pair.distribution(rows)}})


class WindowsPair(unittest.TestCase):
    def test_reused_source_and_mixed_outcomes_stay_separate(self):
        old,new = fixture(False),fixture(True)
        new['samples'][1]['primary_transcript'] = 'changed'
        result = pair.compare(old,new)
        self.assertEqual(result['distinct_source_files'],1)
        self.assertEqual(result['different_primary_transcripts'],['other'])
        self.assertEqual([r['id'] for r in result['changed']],['call','other'])
        self.assertEqual(result['legacy']['false_review'],1)
        self.assertEqual(result['strict']['manual_review'],1)
        self.assertEqual(result['strict']['over_budget'],1)

    def test_source_bytes_are_checked_before_reporting(self):
        old,new = fixture(False),fixture(True)
        with TemporaryDirectory() as folder:
            root = Path(folder)
            for row in old['samples']+new['samples']:
                row['audio_sha256'] = hashlib.sha256(b'source').hexdigest()
            (root/'same.wav').write_bytes(b'source')
            self.assertEqual(pair.compare(old,new,root)['distinct_source_files'],1)
            (root/'same.wav').write_bytes(b'changed')
            with self.assertRaisesRegex(ValueError,'Changed WAV'):
                pair.compare(old,new,root)

    def test_both_reports_cannot_drop_or_relabel_the_same_trial(self):
        plan = pair.benchmark_plan()
        self.assertEqual([8, 16, 9, 16], list(pair.Counter(r[1] for r in plan).values()))
        self.assertEqual(48, sum(r[5] == 'QUEUE_NUMBER' for r in plan))
        fields = ('id', 'dataset', 'voice', 'kind', 'target', 'category', 'audio_file', 'snr_db')
        rows = [dict(zip(fields, r, strict=True)) for r in plan]
        lines = ['\t'.join([*r[:6], 'C:\\synth\\'+r[6], str(r[7])]) for r in plan]
        with TemporaryDirectory() as folder:
            manifest = Path(folder)/'manifest.tsv'
            manifest.write_text('# source\n\n'+'\n'.join(lines), encoding='utf-8-sig')
            self.assertTrue(pair.verify_manifest(manifest, rows, rows))
            older = [{k: v for k, v in row.items() if k != 'category'} for row in rows]
            self.assertFalse(pair.verify_manifest(manifest, older, older))
            for wrong in (rows[1:], rows[::-1], [dict(rows[0], target='X999'), *rows[1:]],
                          [dict(rows[0], category='STATION_GATE'), *rows[1:]], [older[0], *rows[1:]]):
                with self.assertRaises(ValueError):
                    pair.verify_manifest(manifest, wrong, wrong)
            for altered in (lines[1:], lines[::-1], [lines[0].replace('B26','X999'), *lines[1:]],
                            [lines[0]+'\textra', *lines[1:]], [lines[0].rsplit('\t', 1)[0]+'\tnan', *lines[1:]]):
                manifest.write_text('\n'.join(altered), encoding='utf8')
                with self.assertRaises(ValueError):
                    pair.verify_manifest(manifest, rows, rows)

    def test_bad_cue_counts_and_nonfinite_levels_are_rejected(self):
        for field, value in [('instant_wake_count', -1), ('instant_wake_count', False),
                             ('snr_db', float('inf')), ('snr_db', True)]:
            reports = fixture(False), fixture(True)
            for report in reports:
                report['samples'][0][field] = value
            with self.assertRaises(ValueError):
                pair.compare(*reports)

    def test_order_target_file_and_settings_are_paired(self):
        with self.assertRaises(ValueError):
            pair.compare(fixture(False),fixture(False))
        for key,value in [('target','A39'),('audio_sha256','b'*64),('id','other'),('snr_db',8)]:
            changed = fixture(True)
            changed['samples'][0][key] = value
            with self.subTest(key=key),self.assertRaises(ValueError):
                pair.compare(fixture(False),changed)
        changed = fixture(True)
        changed['samples'].reverse()
        with self.assertRaises(ValueError):
            pair.compare(fixture(False),changed)

    def test_cues_timing_secondary_escalation_and_aggregate_mismatches(self):
        for key,value in [('review_decode_ms',6001),('review_decode_ms',float('nan')),
                          ('S4','AUTO'),('instant_wake_count',1),('review_path','')]:
            changed = fixture(True)
            changed['samples'][0][key] = value
            with self.subTest(key=key),self.assertRaises(ValueError):
                pair.compare(fixture(False),changed)
        changed = fixture(True)
        changed['by_dataset']['small'][pair.FINAL]['false_review'] = 123
        with self.assertRaisesRegex(ValueError,'Wrong count'):
            pair.compare(fixture(False),changed)
