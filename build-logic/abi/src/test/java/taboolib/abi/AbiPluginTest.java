package taboolib.abi;

import org.gradle.testkit.runner.GradleRunner;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.ToolProvider;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;
import static org.junit.jupiter.api.Assertions.*;

class AbiPluginTest {
    @TempDir Path temp;
    private Path root;
    private Path lock;
    private Path rules;

    @BeforeEach
    void 建立离线发布仓库() throws Exception {
        root = Files.createDirectory(temp.resolve("示例 工程"));
        Files.writeString(root.resolve("settings.gradle"), "rootProject.name = 'example'\ninclude 'core', 'provider'\n");
        Files.writeString(root.resolve("build.gradle"), """
                plugins { id 'java'; id 'taboolib.abi' }
                tasks.named('checkBinaryApi') {
                    doLast {
                        assert configurations.testRuntimeClasspath.files.empty
                        assert classpath.files.empty
                        assert jvmArgs.contains(['analyzer.jar', 'asm.jar', 'artifacts.jar'].join(File.pathSeparator))
                        assert args == ['inputs.txt']
                    }
                }
                subprojects {
                    apply plugin: 'maven-publish'
                    def delivery = tasks.register('delivery', Copy) {
                        from 'candidate.jar'
                        into layout.buildDirectory
                    }
                    publishing.publications.create('maven', MavenPublication) {
                        artifactId = project.name == 'core' || project.hasProperty('duplicate') ? 'common' : 'provider'
                        artifact(file('build/candidate.jar')) { builtBy delivery }
                        artifact(file('unused.jar')) { classifier = 'sources' }
                    }
                }
                """);
        git("init", "--quiet");
        git("commit", "--allow-empty", "-m", "正式版");
        git("tag", "v1.0.0");
        git("commit", "--allow-empty", "-m", "开发版");

        var api = Files.createDirectories(root.resolve(".github/api"));
        lock = api.resolve("1.0.0.sha256");
        rules = Files.createFile(api.resolve("exceptions.tsv"));
        var baseline = sample("public void previous() {}", true);
        var hash = BinaryApiCheck.digest(baseline);
        Files.writeString(lock, "2\n" + hash + "  common\n" + hash + "  provider\n");
        for (String name : List.of("common", "provider")) {
            var directory = Files.createDirectories(root.resolve("repo/top/wcpe/taboolib/" + name + "/1.0.0"));
            Files.copy(baseline, directory.resolve(name + "-1.0.0.jar"));
            var module = Files.createDirectory(root.resolve(name.equals("common") ? "core" : name));
            Files.copy(baseline, module.resolve("candidate.jar"));
        }
    }

    private void git(String... args) throws Exception {
        var command = new ArrayList<>(List.of("git", "-c", "user.name=Fixture", "-c", "user.email=",
                "-c", "commit.gpgSign=false", "-c", "tag.gpgSign=false"));
        command.addAll(List.of(args));
        var process = new ProcessBuilder(command).directory(root.toFile())
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD).start();
        assertEquals(0, process.waitFor());
    }

    private Path sample(String method, boolean successful) throws IOException {
        Path source = temp.resolve("OpenResult.java");
        Files.writeString(source, """
                package taboolib.common;
                public class OpenResult {
                    public static OpenResult successful(String value) { return new OpenResult(); }
                    public static OpenResult unhandled() { return new OpenResult(); }
                    public boolean isSuccessful() { return %s; }
                    public boolean isUnhandled() { return true; }
                    public String getValue() { return "ok"; }
                    %s
                }
                """.formatted(successful, method));
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, "--release", "8",
                "-Xlint:-options", "-proc:none", "-d", temp.toString(), source.toString()));
        var file = Files.createTempFile(temp, "sample", ".jar");
        try (var jar = new JarOutputStream(Files.newOutputStream(file))) {
            String entry = "taboolib/common/OpenResult.class";
            jar.putNextEntry(new JarEntry(entry));
            Files.copy(temp.resolve(entry), jar);
        }
        return file;
    }

    private GradleRunner runner(String... tasks) {
        var options = new ArrayList<>(List.of("--offline", "--max-workers=2", "-PapiBaselineRepo=repo"));
        options.addAll(List.of(tasks));
        var environment = new HashMap<>(System.getenv());
        environment.remove("GITHUB_STEP_SUMMARY");
        return GradleRunner.create().withProjectDir(root.toFile()).withPluginClasspath()
                .withEnvironment(environment).withArguments(options);
    }

    @Test
    void 根检查按发布坐标构建主包且隔离类路径() {
        var result = runner(":check").build();
        for (String task : List.of(":core:delivery", ":provider:delivery", ":checkBinaryApi")) {
            assertEquals(TaskOutcome.SUCCESS, result.task(task).getOutcome());
        }
        assertTrue(Files.isRegularFile(root.resolve("build/reports/binary-api.md")));
    }

    @Test
    void 缺失基线只阻断需要检查的任务() throws IOException {
        Files.delete(lock);
        assertEquals(TaskOutcome.SUCCESS, runner("help").build().task(":help").getOutcome());
        assertNull(runner(":checkBinaryApi").buildAndFail().task(":checkBinaryApi"));
    }

    @Test
    void 不允许按相同发布坐标覆盖候选() {
        var result = runner(":checkBinaryApi", "-Pduplicate").buildAndFail();
        assertNull(result.task(":core:delivery"));
        assertNull(result.task(":provider:delivery"));
        assertNull(result.task(":checkBinaryApi"));
    }

    @Test
    void 正式版摘要不符时阻断() throws IOException {
        Files.writeString(lock, "2\n" + "0".repeat(64) + "  common\n" + "0".repeat(64) + "  provider\n");
        assertEquals(TaskOutcome.FAILED, runner(":checkBinaryApi").buildAndFail().task(":checkBinaryApi").getOutcome());
    }

    @Test
    void 删除公开方法被阻断且只有精确例外才能放行() throws IOException {
        Files.copy(sample("", true), root.resolve("core/candidate.jar"), REPLACE_EXISTING);
        assertEquals(TaskOutcome.FAILED, runner(":checkBinaryApi").buildAndFail().task(":checkBinaryApi").getOutcome());
        assertTrue(Files.isRegularFile(root.resolve("build/reports/binary-api.md")));
        Files.writeString(rules, "1.0.0\tcommon taboolib/common/OpenResult 删除成员 previous()V\t旧调用方\t改用新入口\n");
        assertEquals(TaskOutcome.SUCCESS, runner(":checkBinaryApi").build().task(":checkBinaryApi").getOutcome());
    }

    @Test
    void 签名未变也必须运行旧消费者() throws IOException {
        Files.copy(sample("public void previous() {}", false), root.resolve("provider/candidate.jar"), REPLACE_EXISTING);
        assertEquals(TaskOutcome.FAILED, runner(":checkBinaryApi").buildAndFail().task(":checkBinaryApi").getOutcome());
        assertTrue(Files.isRegularFile(root.resolve("build/reports/binary-api.md")));
    }
}
