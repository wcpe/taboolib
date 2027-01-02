package taboolib.release;

import org.gradle.testkit.runner.GradleRunner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.gradle.testkit.runner.TaskOutcome.*;
import static org.junit.jupiter.api.Assertions.*;

class ReleasePluginTest {
    private static final String VERSION = "1.1.0-rc.1";
    private static final String PREVIOUS = "1.0.0";
    @TempDir Path root;
    private Path work;
    private ReleaseGate.Candidate candidate;
    private String proofHash;

    @BeforeEach
    void 创建本地候选() throws Exception {
        work = root.resolve("验收 目录");
        Files.createDirectory(root.resolve("common"));
        Files.createDirectory(root.resolve("provider"));
        Files.writeString(root.resolve("settings.gradle"), "rootProject.name = 'example'\ninclude 'common', 'provider'\n");
        Files.writeString(root.resolve("build.gradle"), """
                plugins { id 'taboolib.release' }
                subprojects {
                    apply plugin: 'java'
                    apply plugin: 'maven-publish'
                    group = 'top.wcpe.taboolib'
                    if (project.name != 'provider') java.withSourcesJar()
                    publishing.publications.create('maven', MavenPublication) {
                        if (project.hasProperty('duplicate')) artifactId = 'common'
                        artifact tasks.jar
                        if (project.name != 'provider') artifact tasks.sourcesJar
                    }
                }
                tasks.withType(JavaExec).configureEach {
                    doFirst {
                        assert !environment.keySet().any { it.startsWith('ORG_GRADLE_PROJECT_') }
                    }
                }
                """);
        git("init", "--quiet");
        git("commit", "--allow-empty", "-m", "上一正式版");
        git("tag", "v" + PREVIOUS);
        git("commit", "--allow-empty", "-m", "当前候选");
        var result = runner(":verifyStagedRelease", "-PcandidateComparison").build();
        for (String task : List.of(":stageRelease", ":releaseToolsClasses", ":verifyStagedRelease")) {
            assertEquals(SUCCESS, result.task(task).getOutcome());
        }
        candidate = ReleaseGate.read(work, VERSION, git("rev-parse", "HEAD"), PREVIOUS);
        assertEquals(5, candidate.files().size());
        var index = Files.readAllLines(work.resolve("comparison.tsv"));
        assertEquals(candidate.files().keySet(), CandidateComparison.compare(index, index).keySet());
    }

    private String git(String... args) throws Exception {
        var command = new ArrayList<>(List.of("git", "-c", "user.name=Fixture", "-c", "user.email=",
                "-c", "commit.gpgSign=false", "-c", "tag.gpgSign=false"));
        command.addAll(List.of(args));
        var process = new ProcessBuilder(command).directory(root.toFile())
                .redirectError(ProcessBuilder.Redirect.DISCARD).start();
        String value = new String(process.getInputStream().readAllBytes(), UTF_8).strip();
        assertEquals(0, process.waitFor());
        return value;
    }

    private GradleRunner runner(String... args) {
        var options = new ArrayList<>(List.of("--offline", "--max-workers=2", "--no-parallel", "-PreleaseRehearsal",
                "-Pversion=" + VERSION, "-PreleaseDir=" + work.getFileName()));
        options.addAll(List.of(args));
        var environment = new HashMap<>(System.getenv());
        environment.remove("RELEASE_PROOF_SHA256");
        environment.remove("AFYBROKER_SHA256");
        environment.put("ORG_GRADLE_PROJECT_example", "fixture");
        if (proofHash != null) environment.put("RELEASE_PROOF_SHA256", proofHash);
        return GradleRunner.create().withProjectDir(root.toFile()).withPluginClasspath()
                .withEnvironment(environment).withArguments(options);
    }

    // 仅在临时文件仓库构造测试证明，覆盖交接协议，不执行实机或远程发布。
    private void handoff(String candidateId) throws Exception {
        var approved = Files.createDirectory(work.resolve("approved"));
        Files.copy(work.resolve("manifest.tsv"), approved.resolve("manifest.tsv"));
        Files.copy(work.resolve("repo/" + ReleaseGate.path("provider", VERSION) + ".jar"), candidate.attachment());
        var lines = new ArrayList<String>();
        var hosts = ReleaseGate.servers();
        hosts.remove("afybroker");
        for (var host : hosts.entrySet()) {
            String platform = host.getKey();
            boolean game = ReleaseGate.GAMES.contains(platform);
            for (String mode : ReleaseGate.modes(platform)) {
                for (int round = 1; round <= 2; round++) {
                    var id = ReleaseReceipt.binding(candidateId, platform, mode.equals("previous") ? PREVIOUS : VERSION,
                            game, game && !mode.equals("empty") ? "1.20.1" : null, round, host.getValue());
                    lines.add(id + "\t" + ReleaseReceipt.hash(id.getBytes(UTF_8)));
                }
            }
        }
        proofHash = ReleaseGate.sha(Files.write(approved.resolve("verified.tsv"), lines));
    }

    @Test
    void 预演逐件回读且不触发重复上传() throws Exception {
        handoff(candidate.id());
        var result = runner(":publishCandidate").build();
        assertEquals(SUCCESS, result.task(":verifyReleaseHandoff").getOutcome());
        assertEquals(SUCCESS, result.task(":checkReleaseInputs").getOutcome());
        assertNull(result.task(":preflightRelease"));
        var delivery = work.resolve("delivery");
        for (var item : candidate.files().entrySet()) {
            assertEquals(item.getValue(), ReleaseGate.sha(delivery.resolve(item.getKey())));
        }
        var readback = runner(":verifyRehearsalDelivery").build();
        assertEquals(SUCCESS, readback.task(":verifyRehearsalDelivery").getOutcome());
        assertNull(readback.task(":publishCandidate"));
        assertNull(readback.task(":stageRelease"));
        Files.delete(delivery.resolve(ReleaseGate.path("common", VERSION) + "-sources.jar"));
        assertEquals(FAILED, runner(":verifyRehearsalDelivery").buildAndFail().task(":verifyRehearsalDelivery").getOutcome());
    }

    @Test
    void 旧批次证明即使摘要正确也不可交接() throws Exception {
        handoff("0".repeat(64));
        assertEquals(FAILED, runner(":publishCandidate").buildAndFail().task(":verifyReleaseHandoff").getOutcome());
        assertFalse(Files.exists(work.resolve("delivery")));
    }

    @Test
    void 不可跳过交接或预演时回读正式仓库() throws Exception {
        handoff(candidate.id());
        var skipped = runner(":publishCandidate", "-x", "verifyReleaseHandoff").buildAndFail();
        assertNull(skipped.task(":verifyReleaseHandoff"));
        assertTrue(skipped.getTasks().stream().anyMatch(task -> task.getPath().endsWith(":publishMavenPublicationToRehearsalRepository")
                && task.getOutcome() == FAILED));
        assertFalse(Files.exists(work.resolve("delivery")));
        assertEquals(FAILED, runner(":verifyPublishedRelease").buildAndFail().task(":verifyPublishedRelease").getOutcome());
    }

    @Test
    void 发布和接口检查一样拒绝重复的构件坐标() {
        var result = runner(":stageRelease", "-Pduplicate").buildAndFail();
        assertNull(result.task(":stageRelease"));
        assertNull(result.task(":common:jar"));
    }

    @Test
    void 篡改候选主包必须阻断交接() throws Exception {
        handoff(candidate.id());
        Files.writeString(work.resolve("repo/" + ReleaseGate.path("common", VERSION) + ".jar"), "内容已变更");
        assertEquals(FAILED, runner(":publishCandidate").buildAndFail().task(":verifyReleaseHandoff").getOutcome());
        assertFalse(Files.exists(work.resolve("delivery")));
    }
}
