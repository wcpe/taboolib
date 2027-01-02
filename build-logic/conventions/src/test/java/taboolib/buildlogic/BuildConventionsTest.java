package taboolib.buildlogic;

import org.gradle.testkit.runner.GradleRunner;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class BuildConventionsTest {
    @TempDir Path temp;
    private Path root;

    @BeforeEach
    void createProject() throws IOException {
        root = Files.createDirectory(temp.resolve("示例 工程"));
        Files.createDirectory(root.resolve("child"));
        Files.writeString(root.resolve("settings.gradle"), "rootProject.name = 'example'\ninclude 'child'\n");
        Files.writeString(root.resolve("build.gradle"), """
                plugins { id 'taboolib.build-conventions' }
                def versions = buildVersions
                tasks.register('probe') {
                    doLast {
                        assert project.version == project(':child').version
                        file('result.txt').setText(project.version.toString(), 'UTF-8')
                    }
                }
                tasks.register('baseline') {
                    doLast {
                        file('previous.txt').setText(versions.previousRelease.get(), 'UTF-8')
                        file('revision.txt').setText(versions.revision.get(), 'UTF-8')
                    }
                }
                """);
    }

    private GradleRunner runner(String... args) {
        var options = new ArrayList<>(List.of("--offline", "--max-workers=2"));
        options.addAll(List.of(args));
        return GradleRunner.create().withProjectDir(root.toFile()).withPluginClasspath().withArguments(options);
    }

    private void git(String... args) throws Exception {
        var command = new ArrayList<>(List.of("git", "-c", "user.name=Fixture", "-c",
                "user.email=", "-c", "commit.gpgSign=false", "-c", "tag.gpgSign=false"));
        command.addAll(List.of(args));
        var process = new ProcessBuilder(command).directory(root.toFile())
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD).start();
        assertEquals(0, process.waitFor(), "测试仓库初始化失败");
    }

    private String version(String... args) throws IOException {
        var result = runner(args).build();
        assertEquals(TaskOutcome.SUCCESS, result.task(":probe").getOutcome());
        return Files.readString(root.resolve("result.txt"));
    }

    @Test
    void 无仓库可构建但不能伪造正式基线() throws IOException {
        assertEquals("0.0.0-dev", version("probe"));
        assertEquals("1.2.3-SNAPSHOT", version("probe", "-Pversion=1.2.3-SNAPSHOT"));
        assertEquals(TaskOutcome.FAILED, runner("baseline").buildAndFail().task(":baseline").getOutcome());
    }

    @Test
    void 隔离工作树中的预发布标签与稳定基线分开解析() throws Exception {
        git("init", "--quiet");
        git("add", "settings.gradle", "build.gradle");
        git("commit", "-m", "正式版本");
        git("tag", "v1.2.0");
        git("commit", "--allow-empty", "-m", "预发布版本");
        git("tag", "v1.3.0-rc.1");
        Path checkout = temp.resolve("独立 工作树");
        git("worktree", "add", "--detach", checkout.toString(), "HEAD");
        root = checkout;
        Files.createDirectories(root.resolve("child"));
        assertTrue(Files.isRegularFile(root.resolve(".git")));
        assertEquals("1.3.0-rc.1", version("probe", "baseline"));
        assertEquals("1.2.0", Files.readString(root.resolve("previous.txt")));
        assertEquals("1.4.0-SNAPSHOT", version("probe", "baseline", "-Pversion=1.4.0-SNAPSHOT"));
        assertEquals("1.2.0", Files.readString(root.resolve("previous.txt")));
    }

    @Test
    void 历史只有当前提交时不能使用当前标签做基线() throws Exception {
        git("init", "--quiet");
        git("commit", "--allow-empty", "-m", "唯一提交");
        git("tag", "v1.0.0");
        assertEquals("1.0.0", version("probe"));
        assertEquals(TaskOutcome.FAILED, runner("baseline").buildAndFail().task(":baseline").getOutcome());
    }

    @Test
    void 项目版本与兼容基线分别处理正式标签和预发布标签() throws Exception {
        git("init", "--quiet");
        git("commit", "--allow-empty", "-m", "初始版本");
        git("tag", "v1.2.0");
        git("tag", "v1.10.0");
        git("tag", "v9.0.0-rc.1");
        git("commit", "--allow-empty", "-m", "开发提交");
        git("tag", "v2.0.0-01");
        git("tag", "v02.0.0");
        String development = version("probe");
        assertTrue(development.matches("(1\\.2\\.0|1\\.10\\.0|9\\.0\\.0-rc\\.1)-1-g[0-9a-f]{7,}"));

        git("tag", "v2.0.0-rc.2");
        assertEquals("2.0.0-rc.2", version("probe"));
        assertEquals("1.5.0", version("probe", "-Pversion=1.5.0"));
        git("tag", "-d", "v2.0.0-rc.2");
        git("tag", "v2.0.0");
        assertEquals("2.0.0", version("probe", "baseline"));
        assertEquals("1.10.0", Files.readString(root.resolve("previous.txt")));
        assertTrue(Files.readString(root.resolve("revision.txt")).matches("[a-f0-9]{40}"));
    }
}
