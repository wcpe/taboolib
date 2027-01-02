package taboolib.buildlogic;

import org.gradle.api.GradleException;
import org.gradle.api.Project;
import org.gradle.api.publish.PublishingExtension;
import org.gradle.api.publish.maven.MavenArtifact;
import org.gradle.api.publish.maven.MavenPublication;
import org.gradle.api.publish.maven.tasks.GenerateMavenPom;
import taboolib.artifacts.Artifacts;

import java.io.File;
import java.util.Map;
import java.util.TreeMap;

/** 等所有子项目完成配置后读取实际发布对象，包含 Provider 最终替换的主包。 */
public record PublishedModule(Project project, MavenPublication publication, MavenArtifact main) {
    public static Map<String, PublishedModule> discover(Project root) {
        Map<String, PublishedModule> result = new TreeMap<>();
        for (Project module : root.getSubprojects()) {
            var publishing = module.getExtensions().findByType(PublishingExtension.class);
            if (publishing == null || !(publishing.getPublications().findByName("maven") instanceof MavenPublication pub)) {
                continue;
            }
            String id = pub.getArtifactId();
            var main = pub.getArtifacts().stream().filter(a -> "jar".equals(a.getExtension())
                    && (a.getClassifier() == null || a.getClassifier().isEmpty())).toList();
            if (main.size() != 1 || result.containsKey(id)) {
                throw new GradleException("不能确定 " + module.getPath() + " 的发布主构件");
            }
            result.put(id, new PublishedModule(module, pub, main.getFirst()));
        }
        return result;
    }

    /** 仅发布验收需要源码包和 POM。ABI 检查不能因此触发附属构件的构建。 */
    public Map<String, File> releaseFiles(String version) {
        if (!Artifacts.GROUP.equals(publication.getGroupId()) || !version.equals(publication.getVersion())) {
            throw new GradleException("候选发布坐标不符合要求");
        }
        String id = publication.getArtifactId();
        String prefix = Artifacts.path(id, version);
        Map<String, File> files = new TreeMap<>();
        files.put(prefix + ".jar", main.getFile());
        var pom = project.getTasks().named("generatePomFileForMavenPublication", GenerateMavenPom.class);
        files.put(prefix + ".pom", pom.get().getDestination());
        for (var artifact : publication.getArtifacts()) {
            if (artifact == main) continue;
            if (!"jar".equals(artifact.getExtension()) || !"sources".equals(artifact.getClassifier())
                    || id.equals("provider") || files.putIfAbsent(prefix + "-sources.jar", artifact.getFile()) != null) {
                throw new GradleException("存在未声明或重复的发布构件：" + id);
            }
        }
        if (!id.equals("provider") && !files.containsKey(prefix + "-sources.jar")) {
            throw new GradleException("发布构件缺少源码包：" + id);
        }
        return files;
    }
}
