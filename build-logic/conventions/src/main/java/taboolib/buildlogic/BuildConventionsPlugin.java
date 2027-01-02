package taboolib.buildlogic;

import org.gradle.api.GradleException;
import org.gradle.api.Plugin;
import org.gradle.api.Project;

/** 只应用于根工程，构建插件本身不属于框架发布模块。 */
public final class BuildConventionsPlugin implements Plugin<Project> {
    @Override
    public void apply(Project project) {
        if (project != project.getRootProject()) {
            throw new GradleException("构建约定插件只能应用于根工程");
        }
        var versions = new BuildVersions(project.getProviders(), project.getRootDir(), project.getObjects());
        project.getExtensions().add("buildVersions", versions);
        String version = versions.projectVersion();
        project.allprojects(module -> module.setVersion(version));
    }
}
