"""Keep the measured load window aligned with Android's reset boundary."""
import unittest

from android_smoke import frames_report


class FrameMetricsTests(unittest.TestCase):
    def test_current_completed_frames_only(self):
        summary = 'Stats since: 10000000ns\nTotal frames rendered: 3\nJanky frames: 1 (33.3%)\n'
        header = 'Flags,IntendedVsync,FrameCompleted\n'
        older = '0,5000000,35000000\n'
        flagged = '1,10000001,13000001\n'
        pending = '0,15000000,9223372036854775807\n'
        frames = '0,11000000,21000000\n0,22000000,52000000\n0,52000000,11053000000\n'
        metrics = frames_report(summary + header + older + flagged + pending + frames)
        self.assertEqual(3, metrics['rendered_total'])
        self.assertEqual(3, metrics['sample_n'])
        self.assertEqual(30, metrics['median_ms'])
        self.assertEqual(11001, metrics['max_ms'])
        self.assertEqual(1, metrics['frames_over_100_ms'])

    def test_missing_post_reset_frames_fails(self):
        with self.assertRaisesRegex(AssertionError, 'No valid rendered frames'):
            frames_report('Stats since: 100ns\nTotal frames rendered: 1\n'
                          'Flags,IntendedVsync,FrameCompleted\n0,1,2\n')


if __name__ == '__main__':
    unittest.main()
