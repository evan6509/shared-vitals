import tempfile
import unittest
from pathlib import Path
from xml.etree import ElementTree as ET

from scripts import verify_gametest_report as reports


class GameTestReportTests(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.path = Path(directory.name) / "report.xml"
        self.suite = ET.Element("testsuite")
        for name in reports.REQUIRED_TESTS:
            ET.SubElement(self.suite, "testcase", name=reports.TEST_PREFIX + name)

    def add_linked(self):
        for name in reports.LINKED_TESTS:
            case = ET.SubElement(self.suite, "testcase", name=reports.LINKED_PREFIX + name)
        return case

    def check(self, linked=True):
        ET.ElementTree(self.suite).write(self.path)
        reports.verify(self.path, linked)

    def test_standalone_report_cannot_substitute_for_companion(self):
        self.check(linked=False)
        with self.assertRaisesRegex(ValueError, "actual_linked"):
            self.check()
        self.add_linked()
        self.check()

    def test_skipped_or_failed_companion_is_rejected(self):
        case = self.add_linked()
        for status in ("skipped", "failure", "error"):
            with self.subTest(status=status):
                marker = ET.SubElement(case, status)
                with self.assertRaises(ValueError):
                    self.check()
                case.remove(marker)

    def test_missing_save_regression_is_rejected(self):
        case = self.suite.find(f"testcase[@name='{reports.TEST_PREFIX}peaceful_fractional_saturation_survives_save']")
        self.suite.remove(case)
        with self.assertRaisesRegex(ValueError, "peaceful_fractional"):
            self.check(linked=False)

    def test_scoped_runs_require_the_matching_completed_scenario(self):
        for scenario, name in reports.SCENARIO_TESTS.items():
            with self.subTest(scenario=scenario):
                suite = ET.Element("testsuite")
                case = ET.SubElement(suite, "testcase", name="shared_vitals_tests:" + name)
                ET.ElementTree(suite).write(self.path)
                reports.verify(self.path, scenario=scenario)
                with self.assertRaises(ValueError):
                    reports.verify(self.path, linked=True)
                for other in reports.SCENARIO_TESTS.keys() - {scenario}:
                    with self.assertRaises(ValueError):
                        reports.verify(self.path, scenario=other)
                for status in ("skipped", "failure", "error"):
                    marker = ET.SubElement(case, status)
                    ET.ElementTree(suite).write(self.path)
                    with self.assertRaises(ValueError):
                        reports.verify(self.path, scenario=scenario)
                    case.remove(marker)
