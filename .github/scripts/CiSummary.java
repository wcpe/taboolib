import org.w3c.dom.Element;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/** 即使构建或测试中断，也可由 JDK 直接运行。公开摘要只使用步骤状态、耗时和计数。 */
final class CiSummary {

    private static final Path RESULTS = Path.of("build/test-results/test");
    private static final Path PROVIDER = Path.of("provider").resolve(RESULTS).resolve("TEST-taboolib.common.ProviderArtifactTest.xml");

    public static void main(String[] args) throws Exception {
        System.out.print(summary(Path.of("."), System.getenv()));
    }

    static String summary(Path root, Map<String, String> env) throws IOException, ParserConfigurationException {
        var factory = DocumentBuilderFactory.newDefaultInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        DocumentBuilder parser = factory.newDocumentBuilder();
        // XML 可能在构建中断时只写了一部分。仅记录无效份数，不打印解析器的文件名或错误内容。
        parser.setErrorHandler(new DefaultHandler());
        long tests = 0, failures = 0, errors = 0, skipped = 0;
        int invalid = 0;
        String provider = "无报告";
        try (var reports = Files.find(root, Integer.MAX_VALUE, (path, attrs) ->
                attrs.isRegularFile() && path.getParent().endsWith(RESULTS)
                        && path.getFileName().toString().startsWith("TEST-") && path.toString().endsWith(".xml"))) {
            for (var report : reports.toList()) {
                try (var input = Files.newInputStream(report)) {
                    Element suite = parser.parse(input).getDocumentElement();
                    long total = count(suite, "tests");
                    long failed = count(suite, "failures");
                    long error = count(suite, "errors");
                    long skip = count(suite, "skipped");
                    if (!"testsuite".equals(suite.getTagName()) || failed + error + skip > total) {
                        invalid++;
                        continue;
                    }
                    tests += total;
                    failures += failed;
                    errors += error;
                    skipped += skip;
                    if (root.relativize(report).equals(PROVIDER)) {
                        provider = failed + error > 0 ? "❌ 失败" : total == 0 || skip > 0 ? "已跳过" : "✅ 通过";
                    }
                } catch (SAXException | IOException | NumberFormatException ignored) {
                    invalid++;
                }
            }
        }

        String build = env.getOrDefault("BUILD_RESULT", "");
        String seconds = env.getOrDefault("BUILD_SECONDS", "");
        String duration = seconds.matches("[0-9]+") ? "（" + seconds + " 秒）" : "";
        var text = new StringBuilder("""
                ## TabooLib 构建与测试

                | 检查项 | 结果 |
                | --- | --- |
                | 全量构建、单测、发布坐标和 Incision 原生校验 | %s%s |
                | 四个平台的 Provider 构件校验 | %s |
                | 本地候选构件与清单校验 | %s |
                | 上传本平台测试报告 | %s |

                """.formatted(status(build), duration, provider,
                status(env.getOrDefault("CANDIDATE_RESULT", "")), status(env.getOrDefault("REPORT_RESULT", ""))));
        if (tests > 0) {
            text.append("""
                    | 用例总数 | 通过 | 失败 | 错误 | 跳过 |
                    | ---: | ---: | ---: | ---: | ---: |
                    | %d | %d | %d | %d | %d |

                    统计包含 Gradle 从缓存恢复的测试结果。
                    """.formatted(tests, tests - failures - errors - skipped, failures, errors, skipped));
        } else {
            text.append("未读取到有效的测试用例结果。\n");
        }
        if (invalid > 0) text.append("\n有 ").append(invalid).append(" 份测试报告无法读取，已排除。\n");
        if (build.isEmpty() || build.equals("skipped")) {
            text.append("\n构建未执行，请检查前置步骤。\n");
        } else if (!build.equals("success")) {
            text.append("\n构建未成功完成，已生成的报告可能只覆盖部分用例。请查看构建步骤的日志。\n");
        }
        return text.toString();
    }

    private static int count(Element suite, String name) {
        int value = Integer.parseInt(suite.getAttribute(name));
        if (value < 0) throw new NumberFormatException();
        return value;
    }

    private static String status(String value) {
        return switch (value) {
            case "success" -> "✅ 通过";
            case "failure" -> "❌ 失败";
            case "cancelled" -> "已取消";
            case "skipped" -> "已跳过";
            default -> "未执行";
        };
    }
}
