#!/usr/bin/env python3
"""Checks scripts/check-test-counts.py against made-up device-test results. Run by CI: python3 -I <this file>."""

import contextlib
import glob
import importlib.util
import io
import os
import re
import sys
import tempfile
import unittest

REPO = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
spec = importlib.util.spec_from_file_location(
    "check_test_counts", os.path.join(REPO, "scripts", "check-test-counts.py")
)
counts = importlib.util.module_from_spec(spec)
spec.loader.exec_module(counts)


class CheckTestCountsTest(unittest.TestCase):
    def setUp(self):
        self.root = tempfile.TemporaryDirectory()
        self.addCleanup(self.root.cleanup)

    def write(self, module, build_type, passed=0, failed=0, skipped=0, name="TEST-device.xml"):
        """A JUnit XML file as AGP writes it for a connected run."""
        directory = os.path.join(self.root.name, module, counts.RESULTS, build_type, "emulator-5554")
        os.makedirs(directory, exist_ok=True)
        cases = (
            ["<testcase name='ok' />"] * passed
            + ["<testcase name='bad'><failure>boom</failure></testcase>"] * failed
            + ["<testcase name='later'><skipped /></testcase>"] * skipped
        )
        with open(os.path.join(directory, name), "w", encoding="utf-8") as out:
            out.write(f"<testsuite tests='{len(cases)}'>{''.join(cases)}</testsuite>")

    def run_check(self, *args):
        with contextlib.redirect_stdout(io.StringIO()) as printed:
            status = counts.main([*args, "--root", self.root.name])
        return status, printed.getvalue()

    def full_debug_run(self):
        self.write("app", "debug", passed=16)
        self.write("core/data", "debug", passed=2)
        self.write("core/ocr", "debug", passed=2)
        self.write("core/imaging", "debug", passed=1)
        self.write("core/crypto", "debug", passed=2)
        self.write("core/account", "debug", passed=5)
        self.write("core/pdf", "debug")  # modules without device tests report an empty suite

    def test_a_full_run_passes(self):
        self.full_debug_run()
        status, printed = self.run_check("debug")
        self.assertEqual(status, 0, printed)
        self.assertIn("28 passed", printed)

    def test_an_app_that_crashed_at_startup_fails_although_gradle_passed(self):
        self.full_debug_run()
        self.write("app", "debug", passed=0)
        status, printed = self.run_check("debug")
        self.assertEqual(status, 1)
        self.assertIn("app: 0 tests ran, at least 16 expected", printed)

    def test_failures_and_skips_count_against_the_minimum(self):
        self.full_debug_run()
        self.write("core/ocr", "debug", passed=1, failed=1)
        self.write("core/data", "debug", skipped=1)
        status, printed = self.run_check("debug")
        self.assertEqual(status, 1)
        self.assertIn("core/ocr: 1 failed", printed)
        self.assertIn("core/data: 0 tests ran, at least 2 expected", printed)

    def test_block_store_skipped_without_play_services_fails_the_crypto_minimum(self):
        self.full_debug_run()
        self.write("core/crypto", "debug", passed=1, skipped=1)
        status, printed = self.run_check("debug")
        self.assertEqual(status, 1)
        self.assertIn("core/crypto: 1 tests ran, at least 2 expected", printed)

    def test_results_split_over_several_files_add_up(self):
        self.write("app", "release", passed=10, name="TEST-a.xml")
        self.write("app", "release", passed=6, name="TEST-b.xml")
        self.assertEqual(self.run_check("release")[0], 0)

    def test_missing_results_fail(self):
        status, printed = self.run_check("release")
        self.assertEqual(status, 1)
        self.assertIn("app: no results for release", printed)

    def test_one_module_needs_at_least_one_test_even_when_not_listed(self):
        self.full_debug_run()
        self.assertEqual(self.run_check("debug", "--module", "core/ocr")[0], 0)
        self.assertEqual(self.run_check("debug", "--module", "core/pdf")[0], 1)
        self.write("feature/scan", "debug", passed=3)
        self.assertEqual(self.run_check("debug", "--module", "feature/scan")[0], 0)

    def test_one_module_ignores_the_others(self):
        self.write("core/data", "debug", passed=2)
        status, printed = self.run_check("debug", "--module", "core/data")
        self.assertEqual(status, 0, printed)
        self.assertNotIn("app", printed)


class MinimumsTest(unittest.TestCase):
    """The minimums against the repository itself, so a merge that adds device tests cannot leave a wrong total."""

    def device_tests(self):
        """{module: number of @Test methods under <module>/src/androidTest}, for modules one or two levels down."""
        found = {}
        for depth in ("*", "*/*"):
            for extension in ("kt", "java"):
                pattern = os.path.join(REPO, depth, "src", "androidTest", "**", f"*.{extension}")
                for path in glob.glob(pattern, recursive=True):
                    module = os.path.relpath(path, REPO).replace(os.sep, "/").split("/src/androidTest/", 1)[0]
                    with open(path, encoding="utf-8") as source:
                        tests = len(re.findall(r"^\s*@Test\b", source.read(), re.MULTILINE))
                    if tests:
                        found[module] = found.get(module, 0) + tests
        return found

    def test_each_module_minimum_is_its_number_of_device_tests(self):
        self.assertEqual(counts.MINIMUM["debug"], self.device_tests())

    def test_the_docstring_and_the_release_checklist_give_the_same_totals(self):
        minimum = counts.MINIMUM["debug"]
        total = sum(minimum.values())
        self.assertRegex(counts.__doc__, rf"check-test-counts\.py debug\s+every module: {total}\n")
        # "expect N: app 14, core/data 1, …", which may go on over indented lines.
        expect = r"check-test-counts\.py debug\s+expect (\d+): (.+(?:\n\s+[a-z][\w/]* \d+.*)*)"
        with open(os.path.join(REPO, "docs", "RELEASE-CHECKLIST.txt"), encoding="utf-8") as checklist:
            line = re.search(expect, checklist.read())
        self.assertIsNotNone(line, "no 'expect N: module count, …' after check-test-counts.py debug")
        self.assertEqual(int(line.group(1)), total)
        self.assertEqual({name: int(n) for name, n in re.findall(r"([a-z][\w/]*) (\d+)", line.group(2))}, minimum)


if __name__ == "__main__":
    result = unittest.main(exit=False, verbosity=0).result
    sys.exit(0 if result.wasSuccessful() else 1)
