"""GitHub Actions triggers: nothing heavy runs on the private repo by itself.

The private repo's Actions minutes are nearly used up (3 Dec 2026). Private main trimmed every workflow
(344f38b): pushes run only on main with notes left out, heavy jobs are manual. Jobs and steps added for the
public copy must run on the public repo only, or by hand. Plain text checks (no yaml package needed).
Files missing from the public copy are skipped.
"""
import os
import re
import unittest

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
WF = os.path.join(ROOT, ".github", "workflows")
GUARD = "github.event.repository.private == false || github.event_name == 'workflow_dispatch'"


def read(name):
    path = os.path.join(WF, name)
    if not os.path.exists(path):
        return None
    with open(path, encoding="utf-8-sig") as f:
        return f.read()


def on_block(text):
    m = re.search(r"^on:\n((?:[ \t]+.*\n|\n)*)", text, re.M)
    return m.group(1) if m else ""


def job_block(text, job):
    m = re.search(r"^  %s:\n((?:(?:    .*)?\n)*)" % re.escape(job), text, re.M)
    return m.group(1) if m else ""


class WorkflowTriggerTests(unittest.TestCase):
    def test_every_workflow_cancels_old_runs_and_has_timeouts(self):
        for name in sorted(os.listdir(WF)) if os.path.isdir(WF) else []:
            text = read(name)
            with self.subTest(name=name):
                self.assertIn("concurrency:", text)
                jobs = re.findall(r"^  ([\w-]+):\n", text.split("\njobs:\n", 1)[1], re.M)
                self.assertTrue(jobs)
                for job in jobs:
                    self.assertIn("timeout-minutes:", job_block(text, job), job)

    def test_build_pushes_only_on_main_and_skips_notes(self):
        text = read("build.yml")
        if text is None:
            self.skipTest("no build.yml")
        on = on_block(text)
        self.assertIn("branches: [main]", on)
        self.assertIn("paths-ignore:", on)
        self.assertIn("'**/*.md'", on)

    def test_build_extra_jobs_run_on_private_repo_only_by_hand(self):
        text = read("build.yml")
        if text is None:
            self.skipTest("no build.yml")
        for job in ("build", "tools"):   # the job's own `if:`, not a step's
            self.assertRegex(job_block(text, job), r"(?m)^    if: %s$" % re.escape(GUARD), job)
        step = re.search(r"- name: Unit tests.*\n\s+if: (.*)\n", text)
        self.assertIsNotNone(step)
        self.assertEqual(step.group(1).strip(), GUARD)

    def test_heavy_and_private_workflows_are_manual(self):
        for name in ("emulator.yml", "public-apk.yml"):
            text = read(name)
            if text is None:
                continue
            with self.subTest(name=name):
                on = on_block(text)
                self.assertIn("workflow_dispatch", on)
                self.assertNotIn("push", on)

    def test_signed_build_stays_manual_or_tags(self):
        text = read("build-apk.yml")
        if text is None:
            self.skipTest("private only")
        on = on_block(text)
        self.assertIn("workflow_dispatch", on)
        self.assertIn("tags: ['v*']", on)
        self.assertNotIn("branches", on)


if __name__ == "__main__":
    unittest.main()
