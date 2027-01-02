package taboolib.buildlogic;

import org.gradle.api.GradleException;
import org.gradle.api.model.ObjectFactory;
import org.gradle.api.provider.Provider;
import org.gradle.api.provider.ProviderFactory;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** 项目版本允许预发布标签；ABI 与发布验收只选第一父提交可达的最高稳定版。 */
public final class BuildVersions {
    private static final String NUMBER = "(?:0|[1-9][0-9]*)";
    private static final String PART = "(?:" + NUMBER + "|[0-9]*[A-Za-z-][0-9A-Za-z-]*)";
    private static final Pattern STABLE = Pattern.compile("v" + NUMBER + "\\." + NUMBER + "\\." + NUMBER);
    private static final Pattern RELEASE = Pattern.compile(STABLE + "(?:-" + PART + "(?:\\." + PART + ")*)?");

    private final ProviderFactory providers;
    private final File root;
    private final List<String> headTags;
    private final Provider<String> previousRelease;
    private final Provider<String> revision;

    BuildVersions(ProviderFactory providers, File root, ObjectFactory objects) {
        this.providers = providers;
        this.root = root;
        headTags = tags("--points-at");
        // 两个插件共享首次读取的结果，普通开发任务无需先查询发布历史。
        var baseline = objects.property(String.class);
        baseline.set(providers.provider(() ->
                git("tag", "--merged", "HEAD^", "--sort=-version:refname", "--list", "v*")
                        .lines().filter(STABLE.asMatchPredicate()).findFirst().map(tag -> tag.substring(1))
                        .orElseThrow(() -> new GradleException("找不到上一正式版，请获取完整历史和发布标签"))));
        baseline.finalizeValueOnRead();
        previousRelease = baseline;
        revision = providers.provider(() -> {
            String sha = git("rev-parse", "HEAD");
            if (!sha.matches("[0-9a-f]{40}")) throw new GradleException("无法确定候选提交");
            return sha;
        });
    }

    public List<String> getHeadTags() { return headTags; }
    public Provider<String> getPreviousRelease() { return previousRelease; }
    public Provider<String> getRevision() { return revision; }

    String projectVersion() {
        String explicit = providers.gradleProperty("version").getOrElse("").trim();
        if (!explicit.isEmpty()) return explicit;
        if (!headTags.isEmpty()) return headTags.getFirst().substring(1);

        var merged = tags("--merged");
        if (!merged.isEmpty()) {
            var args = new ArrayList<>(List.of("describe", "--tags", "--long", "--abbrev=7"));
            merged.forEach(tag -> args.add("--match=" + tag));
            String description = git(args.toArray(String[]::new));
            if (!description.isEmpty()) return description.substring(1);
        }
        return "0.0.0-dev";
    }

    private List<String> tags(String filter) {
        return git("tag", "--list", "v*", filter, "HEAD").lines().filter(RELEASE.asMatchPredicate()).toList();
    }

    private String git(String... args) {
        if (!new File(root, ".git").exists()) return "";
        try {
            var output = providers.exec(spec -> {
                spec.workingDir(root);
                spec.commandLine("git");
                spec.args((Object[]) args);
                spec.setIgnoreExitValue(true);
            });
            return output.getResult().get().getExitValue() == 0 ? output.getStandardOutput().getAsText().get().trim() : "";
        } catch (GradleException ignored) {
            // 源码归档和无 Git 环境允许开发版回退，发布与 ABI 所需的历史仍须显式校验。
            return "";
        }
    }
}
