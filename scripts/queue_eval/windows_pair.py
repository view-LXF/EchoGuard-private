"""Pair two Windows SpeechAblationProbe reports without treating repeated audio as independent."""
import argparse
from collections import Counter
import hashlib
import json
from math import isfinite
from pathlib import Path, PureWindowsPath
import re

KEYS = ('id', 'dataset', 'voice', 'kind', 'target', 'snr_db', 'audio_file', 'audio_sha256')
OUTCOMES = ('AUTO', 'REVIEW', 'MISS')
FINAL = 'S4_Full_With_NoiseReview'


def require(ok, why):
    if not ok:
        raise ValueError(why)


PLAN_DIGEST = '282125573ab26e453b521885099b8040e17b6edf096a8cec590dc00113270505'


def benchmark_plan():
    """Read the exact 49 scripts used by desktop/build.ps1 without invoking PowerShell."""
    build = (Path(__file__).resolve().parents[2]/'desktop/build.ps1').read_text(encoding='utf-8-sig')
    source = build.split('$specs = @(', 1)[1].split('$manifestLines =', 1)[0]
    specs = [re.findall("'([^']*)'", line) for line in source.splitlines() if line.strip().startswith('@(')]
    data = json.dumps(specs, ensure_ascii=False, separators=(',', ':')).encode()
    require(len(specs) == 49 and hashlib.sha256(data).hexdigest() == PLAN_DIGEST, 'Changed Windows study plan')
    return [(key, dataset, voice, kind, target, category, key+'.wav', float(snr))
            for key, dataset, voice, kind, target, category, _, snr in specs]


def verify_manifest(manifest, first, second):
    """Do not trust two reports that silently dropped or relabelled the same trial."""
    rows = []
    for line in manifest.read_text(encoding='utf-8-sig').splitlines():
        if not line.strip() or line.startswith('#'):
            continue
        fields = line.split('\t')
        require(len(fields) == 8, 'Expected eight manifest columns')
        *metadata, wav, snr = fields
        rows.append((*metadata, PureWindowsPath(wav).name, float(snr)))
    require(rows == benchmark_plan(), 'Manifest differs from the Windows study plan')
    for report in (first, second):
        require(len(report) == len(rows), 'Missing Windows trial')
        recorded = ['category' in sample for sample in report]
        require(all(recorded) or not any(recorded), 'Partial category data')
        for sample, expected in zip(report, rows, strict=True):
            fields = (sample['id'], sample['dataset'], sample['voice'], sample['kind'], sample['target'],
                      sample.get('category', expected[5]), sample['audio_file'], sample['snr_db'])
            require(fields == expected, 'Report differs from manifest at '+expected[0])
    # Older reports did not record the category. Do not claim independent verification.
    return all('category' in r for r in first + second)


def distribution(rows):
    counts = Counter((r['kind'].startswith('pos_'), r['S4']) for r in rows)
    return dict(total=len(rows), auto_alert=counts[True, 'AUTO'], manual_review=counts[True, 'REVIEW'],
                missed=counts[True, 'MISS'], false_interrupt_auto=counts[False, 'AUTO'],
                false_review=counts[False, 'REVIEW'], true_reject=counts[False, 'MISS'])


def validate(report, strict):
    pipeline = report['pipeline']
    require(pipeline['strict_queue'] is strict, 'Check the order and --strict-queue option')
    require(pipeline['review_budget_ms'] == 6000 and pipeline['review_order'] == 'noise_then_dialect',
            'Unexpected review settings')
    rows = report['samples']
    require(len(rows) == report['sample_count'] == len({r['id'] for r in rows}) and rows,
            'Empty, missing or repeated sample IDs')
    for row in rows:
        require(row['kind'] in ('pos_clean', 'pos_noisy', 'neg_everyday', 'neg_confusion') and
                re.fullmatch('[0-9a-f]{64}', row['audio_sha256']), 'Unknown sample or invalid WAV hash')
        require(all(row[key] in OUTCOMES for key in ('S3', 'S4')), 'Unknown outcome')
        ms = row['review_decode_ms']
        require(type(ms) in (int, float) and isfinite(ms) and ms >= 0 and
                row['review_deadline_ms'] == 6000, 'Invalid review timing')
        require(type(row['instant_wake_count']) is int and row['instant_wake_count'] >= 0, 'Invalid cue count')
        require(type(row['snr_db']) in (int, float) and isfinite(row['snr_db']), 'Invalid SNR')
        require(row['instant_wake_count'] == 0 or row['S3'] == 'AUTO', 'Instant cue omitted')
        if row['S3'] != row['S4']:
            require(row['S3'] == 'MISS' and row['S4'] == 'REVIEW' and ms <= 6000 and
                    row['review_path'] in ('denoise', 'consensus', 'dialect'), 'Invalid secondary alert')
    for prefix, group in [('pos_', 'ALL_POSITIVE'), ('neg_', 'ALL_NEGATIVE')]:
        selected = [r for r in rows if r['kind'].startswith(prefix)]
        require(selected and report['overall'][group][FINAL] == distribution(selected), 'Wrong total for '+group)
    require(set(report['by_dataset']) == {r['dataset'] for r in rows}, 'Missing dataset')
    for group, stats in report['by_dataset'].items():
        require(stats[FINAL] == distribution([r for r in rows if r['dataset'] == group]), 'Wrong count for '+group)
    return rows


def compare(legacy, strict, audio_dir=None, manifest=None):
    first, second = validate(legacy, False), validate(strict, True)
    require({**legacy['pipeline'], 'strict_queue': True} == strict['pipeline'], 'Pipeline mismatch')
    categories = verify_manifest(manifest, first, second) if manifest is not None else False
    changed, different = [], []
    for old, new in zip(first, second, strict=True):
        # Order is relevant. The noise seed depends on the index in the input list.
        require(all(old[k] == new[k] for k in KEYS), 'Different inputs or order at '+old['id'])
        if audio_dir is not None:
            name = old['audio_file']
            require(name == Path(name).name == PureWindowsPath(name).name and name.lower().endswith('.wav'), 'Expected a WAV filename')
            require(hashlib.sha256((audio_dir/name).read_bytes()).hexdigest() == old['audio_sha256'],
                    'Changed WAV for '+old['id'])
        if old['primary_transcript'] != new['primary_transcript']:
            different.append(old['id'])
        if old['S4'] != new['S4']:
            changed.append(dict(id=old['id'], kind=old['kind'], target=old['target'],
                                legacy=old['S4'], strict=new['S4']))

    def summary(rows):
        return dict(**distribution(rows), reviews_attempted=sum(r['S3'] == 'MISS' for r in rows),
                    over_budget=sum(r['review_decode_ms'] > r['review_deadline_ms'] for r in rows))

    return dict(plan_verified=manifest is not None, categories_verified=categories,
                distinct_source_files=len({r['audio_sha256'] for r in first}),
                legacy=summary(first), strict=summary(second), changed=changed,
                different_primary_transcripts=different)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('legacy', type=Path)
    parser.add_argument('strict', type=Path)
    parser.add_argument('--audio-dir', type=Path, help='Verify each WAV and the original manifest.tsv')
    parser.add_argument('--manifest', type=Path, help='Original 49-row manifest if stored separately')
    args = parser.parse_args()
    manifest = args.manifest or (args.audio_dir/'manifest.tsv' if args.audio_dir else None)
    result = compare(*(json.loads(path.read_text(encoding='utf-8-sig')) for path in (args.legacy, args.strict)),
                     audio_dir=args.audio_dir, manifest=manifest)
    print(json.dumps(result, ensure_ascii=False, indent=2))
