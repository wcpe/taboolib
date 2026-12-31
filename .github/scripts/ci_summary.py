"""只把步骤状态、耗时和 JUnit 计数写入公开摘要。"""

import os
import xml.etree.ElementTree as ET
from collections import Counter
from pathlib import Path


STATUS = {"success": "✅ 通过", "failure": "❌ 失败", "cancelled": "已取消", "skipped": "已跳过"}


def read_counts(reports):
    counts = Counter()
    for report in reports:
        try:
            suite = ET.parse(report).getroot()
            values = {key: int(suite.attrib[key]) for key in ("tests", "failures", "errors", "skipped")}
            passed = values["tests"] - values["failures"] - values["errors"] - values["skipped"]
            if suite.tag != "testsuite" or passed < 0 or min(values.values()) < 0:
                raise ValueError
        except (ET.ParseError, OSError, LookupError, ValueError):
            counts["invalid"] += 1
            continue
        counts.update(values)
        counts["passed"] += passed
    return counts


def summary(env, counts):
    def status(key):
        return STATUS.get(env.get(key), "未执行")

    seconds = env.get("BUILD_SECONDS", "")
    duration = f"（{int(seconds)} 秒）" if seconds.isdecimal() else ""
    lines = [
        "## TabooLib 构建与测试",
        "",
        "| 检查项 | 结果 |",
        "| --- | --- |",
        f'| 主源码编译、单测、Provider 组装和 Incision 原生校验 | {status("BUILD_RESULT")}{duration} |',
        f'| 四个平台的 Provider 入口校验 | {status("PROVIDER_RESULT")} |',
        f'| 上传 `test-reports` | {status("REPORT_RESULT")} |',
        "",
    ]
    if counts["tests"]:
        lines.extend([
            "| 用例总数 | 通过 | 失败 | 错误 | 跳过 |",
            "| ---: | ---: | ---: | ---: | ---: |",
            f'| {counts["tests"]} | {counts["passed"]} | {counts["failures"]} | {counts["errors"]} | {counts["skipped"]} |',
            "",
            "统计包含 Gradle 从缓存恢复的测试结果。",
        ])
    else:
        lines.append("未读取到有效的测试用例结果。")
    if counts["invalid"]:
        lines.append(f'\n有 {counts["invalid"]} 份测试报告无法读取，已排除。')
    if env.get("BUILD_RESULT") in ("skipped", None, ""):
        lines.append("\n构建未执行，请检查前置步骤。")
    elif env.get("BUILD_RESULT") != "success":
        lines.append("\n构建未成功完成，已生成的报告可能只覆盖部分用例。请查看构建步骤的日志。")
    elif env.get("PROVIDER_RESULT") == "failure":
        lines.append("\n请查看四个平台的共享提供者入口校验步骤。")
    return "\n".join(lines)


if __name__ == "__main__":
    reports = Path(".").glob("**/build/test-results/test/TEST-*.xml")
    print(summary(os.environ, read_counts(reports)))
