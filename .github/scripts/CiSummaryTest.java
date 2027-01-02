import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CiSummaryTest {

    @TempDir
    Path root;

    private void report(String module, String name, String xml) throws IOException {
        Path results = Files.createDirectories(root.resolve(module).resolve("build/test-results/test"));
        Files.writeString(results.resolve("TEST-" + name + ".xml"), xml);
    }

    @Test
    void 汇总多模块并单列提供者校验() throws Exception {
        report("module/database", "DatabaseTest", "<testsuite tests='7' failures='2' errors='1' skipped='1'/>");
        report("provider", "taboolib.common.ProviderArtifactTest", "<testsuite tests='3' failures='0' errors='0' skipped='0'/>");
        String result = CiSummary.summary(root, Map.of("BUILD_RESULT", "failure", "REPORT_RESULT", "skipped"));
        assertTrue(result.contains("| 10 | 6 | 2 | 1 | 1 |"));
        assertTrue(result.contains("Provider 构件校验 | ✅ 通过"));
        assertTrue(result.contains("❌ 失败"));
        assertTrue(result.contains("已跳过"));
        assertTrue(result.contains("部分用例"));
    }

    @Test
    void 构建中断时只统计可用报告() throws Exception {
        report("provider", "taboolib.common.ProviderArtifactTest", "<testsuite tests='2' failures='1' errors='0' skipped='0'/>");
        report("common", "Broken", "<testsuite");
        report("common", "Invalid", "<testsuite tests='1' failures='2' errors='0' skipped='0'/>");
        report("common", "Negative", "<testsuite tests='1' failures='0' errors='0' skipped='-1'/>");
        report("common", "Missing", "<testsuite/>");
        String result = CiSummary.summary(root, Map.of("BUILD_RESULT", "cancelled"));
        assertTrue(result.contains("| 2 | 1 | 1 | 0 | 0 |"));
        assertTrue(result.contains("Provider 构件校验 | ❌ 失败"));
        assertTrue(result.contains("4 份测试报告无法读取"));
        assertTrue(result.contains("已取消"));
    }

    @Test
    void 无报告时不推断成功() throws Exception {
        String result = CiSummary.summary(root, Map.of());
        assertTrue(result.contains("未读取到有效的测试用例结果"));
        assertTrue(result.contains("前置步骤"));
        assertFalse(result.contains("✅"));
    }

    @Test
    void 候选校验单独报告且跳过不能算通过() throws Exception {
        String failed = CiSummary.summary(root, Map.of("BUILD_RESULT", "success", "CANDIDATE_RESULT", "failure"));
        assertTrue(failed.contains("本地候选构件与清单校验 | ❌ 失败"));
        String skipped = CiSummary.summary(root, Map.of("CANDIDATE_RESULT", "skipped"));
        assertTrue(skipped.contains("本地候选构件与清单校验 | 已跳过"));
        assertFalse(skipped.contains("✅"));
    }

    @Test
    void 摘要不泄露路径或报告正文() throws Exception {
        report("private-path", "Private", """
                <testsuite name="private-name" tests="1" failures="0" errors="0" skipped="0">
                  <system-out>private-output</system-out>
                </testsuite>
                """);
        String result = CiSummary.summary(root, Map.of("BUILD_RESULT", "success", "BUILD_SECONDS", "42", "REPORT_RESULT", "private-value"));
        assertFalse(result.contains("private-"));
        assertTrue(result.contains("42 秒"));
        assertTrue(result.contains("✅ 通过"));
    }
}
