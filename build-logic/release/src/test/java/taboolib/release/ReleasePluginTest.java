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
    private String expectedProvider;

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
                    publishing.repositories.maven {
                        name = 'formal'
                        url = uri('https://example.invalid/releases/')
                    }
                    publishing.publications.create('maven', MavenPublication) {
                        if (project.hasProperty('duplicate')) artifactId = 'common'
                        artifact tasks.jar
                        if (project.name != 'provider') artifact tasks.sourcesJar
                    }
                }
                gradle.taskGraph.whenReady { graph ->
                    assert !graph.allTasks.any { it.name.endsWith('ToFormalRepository') }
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
        assertNull(result.task(":prepareReleaseAttachment"));
        assertNull(result.task(":publishCandidate"));
        assertNull(result.task(":rehearseRelease"));
        assertFalse(Files.exists(work.resolve("delivery")));
        candidate = ReleaseGate.read(work, VERSION, git("rev-parse", "HEAD"), PREVIOUS);
        assertFalse(Files.exists(candidate.attachment()));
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
        return runner(true, args);
    }

    private GradleRunner runner(boolean rehearsal, String... args) {
        var options = new ArrayList<>(List.of("--offline", "--max-workers=2", "--no-parallel",
                "-Pversion=" + VERSION, "-PreleaseDir=" + work.getFileName()));
        if (rehearsal) options.add("-PreleaseRehearsal");
        options.addAll(List.of(args));
        var environment = new HashMap<>(System.getenv());
        environment.remove("RELEASE_PROOF_SHA256");
        environment.remove("AFYBROKER_SHA256");
        environment.remove("RELEASE_PROVIDER_SHA256");
        if (expectedProvider != null) environment.put("RELEASE_PROVIDER_SHA256", expectedProvider);
        environment.put("ORG_GRADLE_PROJECT_example", "fixture");
        if (proofHash != null) environment.put("RELEASE_PROOF_SHA256", proofHash);
        return GradleRunner.create().withProjectDir(root.toFile()).withPluginClasspath()
                .withEnvironment(environment).withArguments(options);
    }

    // 仅在临时文件仓库构造测试证明，覆盖交接协议，不执行实机或远程发布。
    private void handoff(String candidateId) throws Exception {
        var approved = Files.createDirectory(work.resolve("approved"));
        Files.copy(work.resolve("manifest.tsv"), approved.resolve("manifest.tsv"));
        var result = runner(":prepareReleaseAttachment", ":verifyReleaseAttachment").build();
        assertNull(result.task(":stageRelease"));
        assertEquals(SUCCESS, result.task(":verifyReleaseAttachment").getOutcome());
        assertEquals(candidate.provider(), ReleaseGate.sha(candidate.attachment()));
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
    void 完整预演只走文件仓库且回读不会修复损坏或丢失的附件() throws Exception {
        handoff(candidate.id());
        expectedProvider = candidate.provider();
        var result = runner(":rehearseRelease").build();
        for (String task : List.of(":verifyReleaseHandoff", ":prepareRehearsalDelivery", ":publishRehearsal",
                ":verifyRehearsalDelivery", ":rehearseRelease")) {
            assertEquals(SUCCESS, result.task(task).getOutcome());
        }
        for (String task : List.of(":publishCandidate", ":preflightRelease", ":verifyPublishedRelease", ":stageRelease")) {
            assertNull(result.task(task));
        }
        var copy = work.resolve("attachment").resolve(candidate.attachment().getFileName());
        assertEquals(candidate.provider(), ReleaseGate.sha(copy));
        assertFalse(Files.isSameFile(copy, candidate.attachment()));
        Files.writeString(copy, "篡改");
        var changed = runner(":verifyRehearsalDelivery").buildAndFail();
        assertEquals(FAILED, changed.task(":verifyRehearsalDelivery").getOutcome());
        assertNull(changed.task(":publishRehearsal"));
        assertEquals("篡改", Files.readString(copy));
        Files.delete(copy);
        assertEquals(FAILED, runner(":verifyRehearsalDelivery").buildAndFail().task(":verifyRehearsalDelivery").getOutcome());
        assertFalse(Files.exists(copy));
        assertEquals(FAILED, runner(":rehearseRelease").buildAndFail().task(":prepareRehearsalDelivery").getOutcome());
    }

    @Test
    void 缺少预演参数或验收证明时不写入交付目录() {
        var missingFlag = runner(false, ":rehearseRelease").buildAndFail();
        assertEquals(FAILED, missingFlag.task(":rehearseRelease").getOutcome());
        assertNull(missingFlag.task(":publishCandidate"));
        assertNull(missingFlag.task(":preflightRelease"));
        var missingProof = runner(":rehearseRelease").buildAndFail();
        assertEquals(FAILED, missingProof.task(":verifyReleaseHandoff").getOutcome());
        assertFalse(Files.exists(work.resolve("delivery")));
        assertFalse(Files.exists(work.resolve("attachment")));
    }

    @Test
    void 附件准备拒绝覆盖错误文件且只读检查不能补建() throws Exception {
        assertEquals(FAILED, runner(":verifyReleaseAttachment").buildAndFail().task(":verifyReleaseAttachment").getOutcome());
        assertFalse(Files.exists(candidate.attachment()));
        Files.writeString(candidate.attachment(), "旧文件");
        assertEquals(FAILED, runner(":prepareReleaseAttachment").buildAndFail().task(":prepareReleaseAttachment").getOutcome());
        assertEquals("旧文件", Files.readString(candidate.attachment()));
    }

    @Test
    void 只读清单检查不能组装或修复候选() throws Exception {
        var checked = runner(":verifyReleaseManifest").build();
        assertNull(checked.task(":stageRelease"));
        assertEquals(SUCCESS, checked.task(":verifyReleaseManifest").getOutcome());
        var pom = work.resolve("repo/" + ReleaseGate.path("provider", VERSION) + ".pom");
        Files.delete(pom);
        assertEquals(FAILED, runner(":verifyReleaseManifest").buildAndFail().task(":verifyReleaseManifest").getOutcome());
        assertFalse(Files.exists(pom));
    }

    @Test
    void 错配附件摘要和跳过文件交付都不能通过预演() throws Exception {
        handoff(candidate.id());
        expectedProvider = "0".repeat(64);
        var mismatch = runner(":rehearseRelease").buildAndFail();
        assertEquals(FAILED, mismatch.task(":verifyReleaseHandoff").getOutcome());
        assertFalse(Files.exists(work.resolve("delivery")));
        expectedProvider = candidate.provider();
        var incomplete = runner(":rehearseRelease", "-x", ":common:publishMavenPublicationToRehearsalRepository").buildAndFail();
        assertEquals(FAILED, incomplete.task(":publishRehearsal").getOutcome());
        assertNull(incomplete.task(":verifyRehearsalDelivery"));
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
        assertEquals(FAILED, skipped.task(":prepareRehearsalDelivery").getOutcome());
        assertNull(skipped.task(":common:publishMavenPublicationToRehearsalRepository"));
        assertFalse(Files.exists(work.resolve("attachment")));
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
