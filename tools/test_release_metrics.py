"""Exercise release comparisons with synthetic logs and in-memory release metadata."""
from contextlib import redirect_stderr, redirect_stdout
from io import StringIO
import json
import os
from types import SimpleNamespace
import unittest
from unittest.mock import patch

import release_metrics as metrics


class Directory:
    def __init__(self):
        self.files = {}

    def mkdir(self, **kwargs):
        pass

    def __truediv__(self, path):
        return SimpleNamespace(
            is_file=lambda: path in self.files,
            read_text=lambda: self.files[path],
            write_text=lambda body, **kwargs: self.files.update({path: body}),
        )


def release(version):
    return {"tag_name": f"v0.5.0-alpha.{version}", "published_at": f"2026-12-{version:02d}T12:00:00Z",
            "assets": [{"name": f"app-{variant}-{abi}-release.apk", "state": "uploaded", "size": 1_000_000}
                       for abi in metrics.ABI for variant in metrics.VARIANTS]}


class ReleaseMetricsTests(unittest.TestCase):
    def compare(self, dropped, same=False):
        directory = Directory()
        versions = {}
        for revision, side in enumerate(("baseline", "candidate")):
            versions[side] = metrics.describe(release(6 + revision))
            samples = []
            for lost in dropped:
                missed = lost if revision else 0
                fps = 50 if revision else 60
                log = (f"chats512 start=0 end=40 frames={180 - missed} sampledFps={fps} "
                       f"p95Us={14000 if missed else 8000} missedSamples={missed}\n"
                       "messages96 start=90 end=40 frames=180 sampledFps=60 p95Us=8000 missedSamples=0\n"
                       "end sdk=30 pageBytes=4096 process64=false pssKiB=44000")
                sample = metrics.metrics("Status: ok\nTotalTime: 280", log, "x86", 4096)
                samples.append(dict(sample, idle_ticks=0))
            record = dict(samples=samples, abi="x86", page_bytes=4096, benchmark_bytes=1_000_000)
            for variant in metrics.VARIANTS:
                directory.files[f"{side}-{variant}.json"] = json.dumps(record)
        directory.files["releases.json"] = json.dumps(versions)
        if same:
            directory.files["same-build.txt"] = ""
        with redirect_stdout(StringIO()) as output, patch.dict(os.environ, {"GITHUB_STEP_SUMMARY": ""}):
            metrics.report(SimpleNamespace(directory=directory, abi="x86", page=4096))
        return directory.files["comparison.md"], output.getvalue()

    def test_missing_frame_reports_do_not_count_as_a_slowdown(self):
        table, events = self.compare([30, 30, 0])
        self.assertNotIn("::warning::", events)
        self.assertIn("неполная выборка", table)
        self.assertIn("Переписка, FPS | 60 | 60", table)

    def test_two_complete_runs_still_expose_a_slowdown_but_identical_apks_only_show_noise(self):
        table, events = self.compare([0, 30, 0])
        self.assertIn("::warning::x86 lite Список чатов, FPS", events)
        self.assertIn("Список чатов, P95 кадра, мс | 8 | 8", table)
        table, events = self.compare([0, 0, 0], same=True)
        self.assertNotIn("::warning::", events)
        self.assertIn("разброс", table)

    def test_releases_published_before_the_upload_finishes_use_the_completed_sizes(self):
        directory = Directory()
        current = release(7)
        current["assets"][0]["state"] = "new"
        event = {"release": current}
        env = dict(GITHUB_REF_NAME=current["tag_name"], GITHUB_REF_TYPE="tag", GITHUB_EVENT_NAME="release",
                   GITHUB_REPOSITORY=metrics.UPSTREAM, GITHUB_EVENT_PATH="event")
        with patch.dict(os.environ, env), patch.object(metrics.Path, "read_text", return_value=json.dumps(event)), \
                patch.object(metrics, "published", side_effect=[[current, release(6)], [release(7), release(6)]]), \
                patch.object(metrics.time, "sleep"), redirect_stdout(StringIO()):
            metrics.reference(directory)
        result = json.loads(directory.files["releases.json"])
        self.assertEqual(len(result["candidate"]["sizes"]), 8)
        self.assertEqual(result["baseline"]["name"], "v0.5.0-alpha.6")

    def test_incomplete_upload_is_bounded_and_never_uses_another_release(self):
        incomplete = release(7)
        incomplete["assets"][0]["size"] = 0
        with patch.dict(os.environ, {"GITHUB_EVENT_NAME": "release"}), \
                patch.object(metrics, "published", return_value=[release(8)]), \
                patch.object(metrics.time, "sleep") as pause, redirect_stderr(StringIO()) as errors:
            snapshot = metrics.release_sizes(incomplete)
        self.assertEqual(len(snapshot["sizes"]), 7)
        self.assertEqual(snapshot["name"], "v0.5.0-alpha.7")
        self.assertGreater(pause.call_count, 0)
        self.assertLessEqual(pause.call_count, 10)
        self.assertIn("::warning::", errors.getvalue())


if __name__ == "__main__":
    unittest.main()
