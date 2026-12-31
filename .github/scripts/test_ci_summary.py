import unittest
from io import BytesIO

from ci_summary import read_counts, summary


class SummaryTest(unittest.TestCase):
    def test_totals(self):
        reports = [
            BytesIO(b'<testsuite tests="7" failures="2" errors="1" skipped="1"/>'),
            BytesIO(b'<testsuite tests="3" failures="0" errors="0" skipped="0"/>'),
        ]
        self.assertEqual(
            read_counts(reports),
            dict(tests=10, passed=6, failures=2, errors=1, skipped=1),
        )

    def test_partial_reports(self):
        counts = read_counts([
            BytesIO(b'<testsuite tests="2" failures="1" errors="0" skipped="0"/>'),
            BytesIO(b'<testsuite'),
            BytesIO(b'<testsuite tests="1" failures="2" errors="0" skipped="0"/>'),
        ])
        self.assertEqual(counts["invalid"], 2)
        result = summary({"BUILD_RESULT": "failure", "PROVIDER_RESULT": "skipped"}, counts)
        self.assertIn("❌ 失败", result)
        self.assertIn("已跳过", result)
        self.assertIn("部分用例", result)
        self.assertIn("2 份测试报告无法读取", result)

    def test_no_results(self):
        result = summary({}, read_counts([]))
        self.assertIn("未读取到有效的测试用例结果", result)
        self.assertNotIn("✅", result)
        self.assertIn("前置步骤", result)

    def test_private_fields(self):
        report = BytesIO(b'<testsuite name="private-name" tests="1" failures="0" errors="0" skipped="0">'
                         b'<system-out>private-output</system-out></testsuite>')
        result = summary({"BUILD_RESULT": "success", "BUILD_SECONDS": "42", "REPORT_RESULT": "private-value"},
                         read_counts([report]))
        self.assertNotIn("private-", result)
        self.assertIn("42 秒", result)
        self.assertIn("✅ 通过", result)
