package taboolib.buildlogic;

import org.gradle.api.GradleException;
import org.gradle.api.Plugin;
import org.gradle.api.Project;
import org.gradle.api.artifacts.component.ModuleComponentIdentifier;
import org.gradle.api.plugins.BasePlugin;
import org.gradle.api.tasks.JavaExec;
import taboolib.artifacts.Artifacts;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;

/** 仅在仓库根工程比较上一正式版和各模块实际交付的主构件。 */
public final class AbiPlugin implements Plugin<Project> {
    private static final String RELEASES = "https://maven.wcpe.top/repository/maven-tabooproject-release/";

    @Override
    public void apply(Project project) {
        project.getPluginManager().apply(BuildConventionsPlugin.class);
        project.getPluginManager().apply(BasePlugin.class);
        var version = project.getExtensions().getByType(BuildVersions.class).getPreviousRelease();
        var lock = version.map(v -> project.file(".github/api/" + v + ".sha256"));
        var baseline = project.getConfigurations().create("apiBaseline");
        baseline.setCanBeConsumed(false);
        baseline.setTransitive(false);
        baseline.defaultDependencies(dependencies -> {
            for (String name : modules(lock.get())) {
                dependencies.add(project.getDependencies().create(Artifacts.GROUP + ":" + name + ":" + version.get() + "@jar"));
            }
        });
        var releases = project.getRepositories().maven(repo -> {
            repo.setName("ReleasedApi");
            repo.setUrl(project.hasProperty("apiBaselineRepo") ? project.file(project.property("apiBaselineRepo")).toURI()
                    : project.uri(RELEASES));
            repo.metadataSources(sources -> sources.artifact());
        });
        project.getRepositories().exclusiveContent(content -> {
            content.forRepositories(releases);
            content.filter(filter -> filter.includeGroup(Artifacts.GROUP));
        });

        var verify = project.getTasks().register("checkBinaryApi", JavaExec.class, task -> {
            task.setGroup("verification");
            task.setDescription("比较上一正式版的模块和 Provider，并运行旧消费者");
            task.getMainClass().set("taboolib.abi.BinaryApiCheck");
            task.setMaxHeapSize("512m");
            // Windows 启动器可能按系统代码页解释参数。只在命令行上使用相对的 ASCII 文件名。
            task.setWorkingDir(task.getTemporaryDir());
            task.jvmArgs("-cp", String.join(File.pathSeparator, "analyzer.jar", "asm.jar", "artifacts.jar"));
            task.args("inputs.txt");
        });
        project.getTasks().named("check").configure(task -> task.dependsOn(verify));

        // Provider 在自己的构建脚本中替换主构件，需等所有模块配置完成再读取。
        project.getGradle().projectsEvaluated(ignored -> verify.configure(task -> {
            var candidates = PublishedModule.discover(project);
            candidates.values().forEach(module -> task.dependsOn(module.main().getBuildDependencies()));
            task.getInputs().files(baseline);
            var exceptions = project.file(".github/api/exceptions.tsv");
            var report = project.getLayout().getBuildDirectory().file("reports/binary-api.md");
            var artifacts = baseline.getIncoming().getArtifacts();
            task.doFirst(action -> {
                extract(task, "analyzer.jar");
                extract(task, "asm.jar");
                extract(task, "artifacts.jar");
                var inputs = new ArrayList<>(List.of(version.get(), lock.get().getAbsolutePath(),
                        exceptions.getAbsolutePath(), report.get().getAsFile().getAbsolutePath()));
                for (var artifact : artifacts) {
                    var id = (ModuleComponentIdentifier) artifact.getId().getComponentIdentifier();
                    inputs.addAll(List.of("old", id.getModule(), artifact.getFile().getAbsolutePath()));
                }
                candidates.forEach((name, module) -> inputs.addAll(List.of("new", name, module.main().getFile().getAbsolutePath())));
                try {
                    Files.write(task.getTemporaryDir().toPath().resolve("inputs.txt"), inputs);
                } catch (IOException failure) {
                    throw new GradleException("无法写入二进制检查参数", failure);
                }
            });
        }));
    }

    private static List<String> modules(File lock) {
        if (!lock.isFile()) {
            throw new GradleException("缺少正式版二进制基线 " + lock.getName() + "，请按兼容性文档生成清单");
        }
        try {
            return Files.readAllLines(lock.toPath()).stream().skip(1).map(line -> {
                if (!line.matches("[a-f0-9]{64}  [a-z0-9-]+")) throw new GradleException("二进制基线清单无效");
                return line.split("  ")[1];
            }).toList();
        } catch (IOException failure) {
            throw new GradleException("无法读取二进制基线清单", failure);
        }
    }

    private static void extract(JavaExec task, String name) {
        File file = new File(task.getTemporaryDir(), name);
        try (var stream = AbiPlugin.class.getResourceAsStream("/taboolib-abi/" + name)) {
            if (stream == null) throw new GradleException("缺少检查器资源 " + name);
            Files.copy(stream, file.toPath(), StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException failure) {
            throw new GradleException("无法准备检查器资源 " + name, failure);
        }
    }
}
