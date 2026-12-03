"""The kit's bash scripts with a fake adb: local.env, env vars, line endings, results.

Needs bash; skipped on Windows (the fake adb is a bash script). Never touches a phone.
"""
import os
import shutil
import stat
import subprocess
import tempfile
import unittest

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
BASH = shutil.which("bash")

FAKE_ADB = r"""#!/bin/bash
echo "$*" >> "$(dirname "$0")/calls.log"
args="$*"
case "$args" in
  devices*) printf 'List of devices attached\nSER1\tdevice\n' ;;
  *"pm path"*) ;;
  *" install "*) echo Success ;;
  *"am start"*bad_app*) echo "Error: Activity class {x} does not exist."; exit 1 ;;
  *"am start"*) echo "Status: ok" ;;
esac
exit 0
"""


@unittest.skipIf(os.name == "nt" or not BASH, "needs bash on Linux or macOS")
class KitScriptTests(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.mkdtemp(prefix="kit_")
        self.addCleanup(shutil.rmtree, self.dir, True)
        os.makedirs(os.path.join(self.dir, "kit", "t"))
        for rel in ("kit/install_fam.sh", "kit/ui.sh", "kit/t/lib.sh"):
            shutil.copy(os.path.join(ROOT, rel), os.path.join(self.dir, rel))
        self.tools = self.fake_tools("tools_from_file")

    def fake_tools(self, name):
        pt = os.path.join(self.dir, name, "pt35", "platform-tools")
        os.makedirs(pt)
        adb = os.path.join(pt, "adb.exe")
        with open(adb, "w") as f:
            f.write(FAKE_ADB)
        os.chmod(adb, os.stat(adb).st_mode | stat.S_IEXEC)
        return os.path.join(self.dir, name)

    def env_file(self, tools=None, serial="SER1"):
        with open(os.path.join(self.dir, "kit", "local.env"), "w") as f:
            f.write('TOOLS="%s"\nSERIAL=%s\n' % (tools or self.tools, serial))

    def rollout(self, names, eol="\n"):
        with open(os.path.join(self.dir, "kit", "rollout.txt"), "w", newline="") as f:
            f.write(eol.join(names) + eol)

    def run_install(self, env=None):
        e = {k: v for k, v in os.environ.items() if k not in ("TOOLS", "SERIAL")}
        e.update(env or {})
        # Run from the repo root, the way the README says.
        return subprocess.run([BASH, "kit/install_fam.sh"], cwd=self.dir, env=e,
                              capture_output=True, text=True, timeout=60)

    def calls(self, tools=None):
        p = os.path.join(tools or self.tools, "pt35", "platform-tools", "calls.log")
        if not os.path.exists(p):
            return ""
        with open(p) as f:
            return f.read()

    def test_run_from_repo_root_reads_local_env(self):
        self.env_file()
        self.rollout(["app_a", "app_b"])
        r = self.run_install()
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertIn("INSTALL DONE ok=2 fail=0", r.stdout)
        self.assertIn("install -r", self.calls())

    def test_windows_line_endings_in_rollout(self):
        self.env_file()
        self.rollout(["app_a", "app_b"], eol="\r\n")
        r = self.run_install()
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertNotIn("\r", self.calls())
        self.assertIn("/apk/fam/app_a.apk", self.calls())

    def test_local_env_wins_over_env_vars(self):
        # As in the kit scripts: kit/local.env is sourced last.
        self.env_file()
        other = self.fake_tools("tools_from_env")
        self.rollout(["app_a"])
        r = self.run_install({"TOOLS": other})
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertIn("install -r", self.calls())
        self.assertEqual(self.calls(other), "")

    def test_env_vars_used_without_local_env(self):
        other = self.fake_tools("tools_from_env")
        self.rollout(["app_a"])
        r = self.run_install({"TOOLS": other, "SERIAL": "SER1"})
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertIn("install -r", self.calls(other))

    def test_missing_settings_stop_with_a_clear_message(self):
        self.rollout(["app_a"])
        r = self.run_install()
        self.assertEqual(r.returncode, 2)
        self.assertIn("Set TOOLS in kit/local.env", r.stdout)
        self.env_file(serial="")
        r = self.run_install()
        self.assertEqual(r.returncode, 2)
        self.assertIn("No phone serial", r.stdout)

    def test_failed_setup_is_not_counted_as_ok(self):
        self.env_file()
        self.rollout(["app_a", "bad_app"])
        r = self.run_install()
        self.assertNotEqual(r.returncode, 0)
        self.assertIn("INSTALL DONE ok=1 fail=1", r.stdout)
        self.assertIn("FAIL setup bad_app", r.stdout)

    def test_lib_sh_sourced_from_repo_root(self):
        self.env_file()
        r = subprocess.run([BASH, "-c", '. kit/t/lib.sh && echo "A=$A" && type ours >/dev/null && pwd'],
                           cwd=self.dir, capture_output=True, text=True, timeout=30,
                           env={k: v for k, v in os.environ.items() if k not in ("TOOLS", "SERIAL")})
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertIn("A=%s/pt35/platform-tools/adb.exe" % self.tools, r.stdout)
        self.assertTrue(r.stdout.strip().endswith(os.path.join(self.dir, "kit")) or
                        r.stdout.strip().endswith(os.path.realpath(os.path.join(self.dir, "kit"))))

    def test_ui_sh_reads_local_env_from_any_folder(self):
        self.env_file()
        r = subprocess.run([BASH, "-c", '. kit/ui.sh && echo "T=$TOOLS S=$SERIAL U=$UITXT"'],
                           cwd=self.dir, capture_output=True, text=True, timeout=30,
                           env={k: v for k, v in os.environ.items() if k not in ("TOOLS", "SERIAL")})
        self.assertIn("T=%s S=SER1" % self.tools, r.stdout)
        self.assertIn("/kit/ui.txt", r.stdout)


class LineEndingTests(unittest.TestCase):
    def test_shell_scripts_are_stored_with_lf(self):
        # The index is what every checkout starts from, whatever core.autocrlf says.
        r = subprocess.run(["git", "ls-files", "--eol", "--", "*.sh", "kit/rollout.txt",
                            "LatestFirst/proxy/apps.txt"], cwd=ROOT, capture_output=True, text=True)
        if r.returncode != 0 or not r.stdout.strip():
            self.skipTest("not a git checkout")
        for line in r.stdout.splitlines():
            self.assertTrue(line.startswith("i/lf"), line)

    def test_gitattributes_keeps_scripts_lf(self):
        with open(os.path.join(ROOT, ".gitattributes")) as f:
            text = f.read()
        self.assertIn("*.sh text eol=lf", text)

@unittest.skipIf(os.name == "nt", "file modes do not exist on Windows")
class ScriptModeTests(unittest.TestCase):
    """The scripts people run themselves are executable, so ./kit/install_fam.sh works too."""

    def test_runnable_scripts_are_executable(self):
        for rel in ("kit/install_fam.sh", "LatestFirst/usbfix.sh", "ci/emulator/build.sh"):
            path = os.path.join(ROOT, *rel.split("/"))
            if not os.path.exists(path):
                continue  # not every script is in every copy
            with open(path, "rb") as f:
                self.assertTrue(f.readline().startswith(b"#!"), rel + " has no #! line")
            self.assertTrue(os.stat(path).st_mode & stat.S_IXUSR, rel + " is not executable")


class RolloutListTests(unittest.TestCase):
    """Every helper named in a rollout list (his own, or the public copy's example) exists in apps.txt."""

    def test_rollout_lists_name_real_helpers(self):
        with open(os.path.join(ROOT, "LatestFirst", "proxy", "apps.txt"), encoding="utf-8") as f:
            helpers = {l.split("|")[0].strip() for l in f if l.strip()}
        lists = [p for p in (os.path.join(ROOT, "kit", "rollout.txt"),
                             os.path.join(ROOT, ".publicoverlay", "kit", "rollout.txt")) if os.path.exists(p)]
        self.assertTrue(lists)
        for path in lists:
            with open(path, encoding="utf-8") as f:
                names = [l.strip() for l in f if l.strip()]
            self.assertTrue(names, path)
            for n in names:
                self.assertIn(n, helpers, "%s: %s is not in apps.txt" % (path, n))


if __name__ == "__main__":
    unittest.main()
