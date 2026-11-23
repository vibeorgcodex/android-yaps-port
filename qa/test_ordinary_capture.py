"""Check the preconditions for a first-launch Collection screenshot without a device."""
import importlib.util
from pathlib import Path
import unittest
from unittest.mock import Mock, patch
from PIL import Image, ImageDraw


spec = importlib.util.spec_from_file_location("capture", Path(__file__).with_name("capture-android.py"))
capture = importlib.util.module_from_spec(spec)
spec.loader.exec_module(capture)


class OrdinaryCollectionCaptureTests(unittest.TestCase):
    def test_wave_motion_requires_changing_art_on_both_sides_of_the_header(self):
        first = Image.new("RGB", (402, 874), (84, 60, 50))
        later = first.copy()
        draw = ImageDraw.Draw(later)
        draw.rectangle((270, 0, 401, 25), fill="white")
        self.assertFalse(capture.wave_difference(first, later, first.size)["pass"])
        draw.rectangle((76, 140, 326, 191), fill=(30, 60, 90))
        self.assertFalse(capture.wave_difference(first, later, first.size)["pass"])
        draw.rectangle((108, 51, 294, 60), fill=(30, 60, 90))
        self.assertTrue(capture.wave_difference(first, later, first.size)["pass"])
        self.assertFalse(capture.wave_difference(Image.new("RGB", first.size), later, first.size)["pass"])

    def test_tab_chrome_can_arrive_before_the_seeded_home_content(self):
        device = Mock(capture_sdk=26)
        device.run.return_value = f'mCurrentFocus=Window{{ {capture.PACKAGE}/.MainActivity }}'
        chrome = {key: {"selected": key == "tab_home"} for key in capture.ROOT_IDS}
        complete = dict(chrome, recent_first_art={"selected": False})
        with patch.object(capture, "parse_views", side_effect=[chrome, complete]) as parse, \
                patch.object(capture.time, "sleep"):
            self.assertIs(capture.wait_for_views(device, "home", 10, ("recent_first_art",)), complete)
        self.assertEqual(parse.call_count, 2)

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
