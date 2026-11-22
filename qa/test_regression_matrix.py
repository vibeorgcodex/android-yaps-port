"""Ensure an interrupted device matrix cannot publish a successful report."""
import importlib.util
import json
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch


spec = importlib.util.spec_from_file_location('matrix', Path(__file__).with_name('regression-matrix.py'))
matrix = importlib.util.module_from_spec(spec)
spec.loader.exec_module(matrix)


class MatrixCompletionTests(unittest.TestCase):
    def test_interruption_and_unexpected_errors_leave_a_failed_report(self):
        for error in (KeyboardInterrupt(), TypeError('unexpected result')):
            with self.subTest(error=type(error).__name__), tempfile.TemporaryDirectory() as directory:
                output = Path(directory) / 'evidence'
                arguments = ['matrix', '--apk', 'app.apk', '--test-apk', 'checks.apk', '--output', str(output)]
                with patch.object(sys, 'argv', arguments), patch.object(matrix.Device, 'shell', side_effect=error):
                    with self.assertRaises(type(error)) as caught:
                        matrix.main()
                self.assertIs(caught.exception, error)
                report = json.loads((output / 'matrix.json').read_text())
                self.assertEqual(report['status'], 'failed')
                self.assertIn(type(error).__name__, report['error'])
