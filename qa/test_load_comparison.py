"""Exercise the load comparison CLI with synthetic runs and known metric distributions."""
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest


COMPARISON = Path(__file__).with_name('compare-load.py')


def synthetic_run(group, index):
    return {
        'context': {
            'schema': 1, 'run_id': f'synthetic-{group}-{index}',
            'apk_sha256': ('a' if group == 'baseline' else 'b') * 64,
            'workload_sha256': 'c' * 64, 'hardware_sha256': 'd' * 64,
            'model': 'synthetic emulator', 'sdk': '26', 'abi': 'x86_64',
            'build_fingerprint': 'synthetic-android-26', 'start_mode': 'force-stop',
            'width_px': 804, 'height_px': 1748, 'density_dpi': 320,
            'width_dp': 402, 'height_dp': 874,
        },
        'cycles': 4, 'tab_taps': 20, 'mix_swipes': 4,
        'pss_kib': [80 * 1024, 100 * 1024, 90 * 1024, 85 * 1024],
        'pss_peak_kib': 100 * 1024,
        'frames': {'sample_n': 100, 'median_ms': 10, 'p95_ms': 20},
    }


class LoadComparisonTests(unittest.TestCase):
    def setUp(self):
        self.baseline = [synthetic_run('baseline', i) for i in range(5)]
        self.candidate = [synthetic_run('candidate', i) for i in range(5)]

    def compare(self, expected_code):
        with tempfile.TemporaryDirectory() as directory:
            args = [sys.executable, str(COMPARISON)]
            for group, runs in [('baseline', self.baseline), ('candidate', self.candidate)]:
                args.append('--' + group)
                for i, run in enumerate(runs):
                    if i % 2:
                        report = {'status': 'passed', 'tests': [
                            {'name': 'reference-load', 'pass': True, **run}]}
                    else:
                        report = {'outputs': {'reference': {'stress': run}}}
                    path = Path(directory, f'{group}-{i}.json')
                    path.write_text(json.dumps(report), encoding='utf-8')
                    args.append(str(path))
            completed = subprocess.run(args, capture_output=True, text=True, check=False)
        self.assertEqual(expected_code, completed.returncode, completed.stderr + completed.stdout)
        return completed

    def test_five_runs_in_both_report_formats_use_the_group_median(self):
        self.candidate[0]['frames']['p95_ms'] = 110
        result = json.loads(self.compare(0).stdout)
        self.assertTrue(result['pass'])
        p95 = next(row for row in result['results'] if row['metric'] == 'frame_p95_ms')
        self.assertEqual([110, 20, 20, 20, 20], p95['candidate'])
        self.assertEqual(20, p95['candidate_median'])
        self.assertEqual(4, p95['allowed_increase'])

    def test_median_frame_and_memory_regressions_exceed_their_budgets(self):
        for run in self.candidate[:3]:
            run['frames'].update(median_ms=13, p95_ms=25)
            run['pss_kib'][1] = run['pss_peak_kib'] = 116 * 1024
        result = json.loads(self.compare(1).stdout)
        self.assertFalse(result['pass'])
        self.assertEqual({row['metric']: (row['allowed_increase'], row['pass']) for row in result['results']},
                         {'sampled_peak_pss_mib': (15, False),
                          'frame_median_ms': (2, False), 'frame_p95_ms': (4, False)})

    def test_copied_run_across_groups_is_rejected(self):
        self.candidate[-1]['context']['run_id'] = self.baseline[0]['context']['run_id']
        self.assertIn('duplicate run', self.compare(2).stderr)

    def test_different_start_conditions_are_rejected(self):
        for run in self.candidate:
            run['context']['start_mode'] = 'warm'
        self.assertIn('incompatible groups: start_mode', self.compare(2).stderr)

    def test_an_under_sampled_run_is_rejected(self):
        self.candidate[2]['frames']['sample_n'] = 59
        self.assertIn('fewer than 60 measured frames', self.compare(2).stderr)

    def test_four_reports_are_insufficient(self):
        self.baseline.pop()
        self.assertIn('need at least 5 independent reports', self.compare(2).stderr)


if __name__ == '__main__':
    unittest.main()
