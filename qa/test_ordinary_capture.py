"""Check the preconditions for a first-launch Collection screenshot without a device."""
import importlib.util
from pathlib import Path
import unittest
from unittest.mock import Mock


spec = importlib.util.spec_from_file_location("capture", Path(__file__).with_name("capture-android.py"))
capture = importlib.util.module_from_spec(spec)
spec.loader.exec_module(capture)


class OrdinaryCollectionCaptureTests(unittest.TestCase):
    def test_only_an_explicit_absent_active_network_is_accepted(self):
        device = Mock()
        for state in ('none', 'null', '-1'):
            device.shell.return_value = f'Active default network: {state}\n'
            self.assertIn(state, capture.offline_state(device))
        for report in ('Active default network: 102', 'unreadable service'):
            device.shell.return_value = report
            with self.assertRaises(ValueError):
                capture.offline_state(device)

    def test_new_package_marker_must_describe_the_current_android_user(self):
        device = Mock()
        package = '  User 0: installed=true notLaunched=false\n  User 10: installed=true notLaunched=true'
        device.shell.side_effect = ['10', package]
        self.assertEqual('package notLaunched=true', capture.check_fresh_namespace(device)['verified_by'])
        device.shell.side_effect = ['0', package, '0', '.\n..\nshared_prefs', 'regression_library.xml']
        with self.assertRaisesRegex(ValueError, 'Previously used'):
            capture.check_fresh_namespace(device)

    def test_existing_primary_user_preferences_do_not_mark_the_qa_account_used(self):
        device = Mock()
        device.shell.side_effect = ['0', 'User 0: notLaunched=false', '0',
                                    'shared_prefs\nfiles', 'library.xml\ninterface.xml', 'library-downloads']
        result = capture.check_fresh_namespace(device)
        self.assertEqual('no regression preferences or files before launch', result['verified_by'])


if __name__ == '__main__':
    unittest.main()
