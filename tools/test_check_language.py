"""The offline probe can retry a failed hierarchy dump, never a user action."""

import subprocess
import unittest
from unittest.mock import patch

import check_language as probe


class LanguageProbeTest(unittest.TestCase):
    @patch.object(probe.time, "sleep")
    @patch.object(probe, "adb")
    def test_recovers_from_a_crashed_dump_without_reading_a_stale_tree(self, adb, sleep):
        xml = (
            f'<hierarchy><node package="{probe.PACKAGE}" enabled="true" '
            'content-desc="Language, English" bounds="[10,20][30,40]"/></hierarchy>'
        )
        adb.side_effect = [subprocess.CalledProcessError(139, "uiautomator"), probe.DUMP, xml]
        self.assertEqual(probe.wait_for("Language, English"), ("20", "30"))
        dump = ("shell", "uiautomator", "dump", probe.DUMP)
        self.assertEqual([call.args for call in adb.call_args_list],
                         [dump, dump, ("exec-out", "cat", probe.DUMP)])

    @patch.object(probe.time, "sleep")
    @patch.object(probe, "adb")
    def test_persistent_crash_and_other_errors_fail_the_probe(self, adb, sleep):
        for code, attempts in [(139, 5), (1, 1)]:
            adb.reset_mock()
            adb.side_effect = subprocess.CalledProcessError(code, "uiautomator")
            with self.assertRaises(subprocess.CalledProcessError) as failure:
                probe.wait_for("Language, English")
            self.assertEqual(failure.exception.returncode, code)
            self.assertEqual(adb.call_count, attempts)


if __name__ == "__main__":
    unittest.main()
