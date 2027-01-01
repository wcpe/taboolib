package taboolib.common.env;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.tabooproject.reflex.ClassAnnotation;
import org.tabooproject.reflex.ReflexClass;
import taboolib.common.ClassAppender;
import taboolib.common.DependencySource;
import taboolib.common.LocalArtifactCache;
import taboolib.common.PrimitiveIO;
import taboolib.common.PrimitiveSettings;
import taboolib.common.RuntimeCache;
import taboolib.common.env.aether.AetherResolver;
import taboolib.common.env.legacy.Artifact;
import taboolib.common.env.legacy.Dependency;
import taboolib.common.env.legacy.DependencyDownloader;
import taboolib.common.env.legacy.Repository;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static taboolib.common.PrimitiveIO.t;

public class RuntimeEnvDependency {

    private final String defaultLibrary = PrimitiveSettings.FILE_LIBS;
    private final String defaultRepositoryCentral = PrimitiveSettings.REPO_CENTRAL;

    private static boolean isAetherFound;

    static {
        // 当服务端版本在 1.17+ 时，可借助服务端自带的 Aether 库完成依赖下载，兼容性更高。
        // 同时停止对 Legacy 的支持。
        try {
            Class.forName("org.eclipse.aether.graph.Dependency");
            isAetherFound = true;
        } catch (ClassNotFoundException e) {
            isAetherFound = false;
        }
        // Mohist 直接不用 Aether
        try {
            Class.forName("com.mohistmc.MohistMC");
            isAetherFound = false;
        } catch (ClassNotFoundException ignored) {
        }
        // 强制使用 Legacy
        if (PrimitiveSettings.ENABLE_LEGACY_DEPENDENCY_RESOLVER) {
            isAetherFound = false;
        }
    }

    public List<ParsedDependency> getDependency(@NotNull ReflexClass clazz) {
        List<ParsedDependency> dependencyList = new ArrayList<>();
        ClassAnnotation runtimeDependency = clazz.getAnnotationIfPresent(RuntimeDependency.class);
        if (runtimeDependency != null) {
            dependencyList.add(new ParsedDependency(runtimeDependency.properties()));
        }
        ClassAnnotation runtimeDependencies = clazz.getAnnotationIfPresent(RuntimeDependencies.class);
        if (runtimeDependencies != null) {
            runtimeDependencies.mapList("value").forEach(map -> dependencyList.add(new ParsedDependency(map)));
        }
        return dependencyList;
    }

    public int loadDependency(@NotNull ReflexClass clazz) throws Throwable {
        int total = 0;
        List<ParsedDependency> dependencies = getDependency(clazz);
        if (dependencies != null) {
            File baseFile = new File(defaultLibrary);
            for (ParsedDependency dep : dependencies) {
                total++;
                String allTest = dep.test();
                List<String> tests = new ArrayList<>();
                if (allTest.contains(",")) {
                    tests.addAll(Arrays.asList(allTest.split(",")));
                } else {
                    tests.add(allTest);
                }
                if (!tests.isEmpty() && tests.stream().allMatch(this::test)) {
                    continue;
                }
                List<JarRelocation> relocation = new ArrayList<>();
                List<String> relocate = dep.relocate();
                if (relocate.size() % 2 != 0) {
                    throw new IllegalStateException("invalid relocate format");
                }
                for (int i = 0; i + 1 < relocate.size(); i += 2) {
                    String from = relocate.get(i);
                    String to = relocate.get(i + 1);
                    // 移除前缀
                    if (from.startsWith("!")) from = from.substring(1);
                    if (to.startsWith("!")) to = to.substring(1);
                    relocation.add(new JarRelocation(from, to));
                }
                String url = dep.value().startsWith("!") ? dep.value().substring(1) : dep.value();
                loadDependency(url, baseFile, relocation, dep.repository(), dep.ignoreOptional(), dep.ignoreException(), dep.transitive(), dep.scopes(), dep.external(), dep.excludes());
            }
        }
        return total;
    }

    public void loadDependency(@NotNull String url) throws Throwable {
        loadDependency(url, new File(defaultLibrary));
    }

    public void loadDependency(@NotNull String url, @Nullable String repository) throws Throwable {
        loadDependency(url, new File(defaultLibrary), repository);
    }

    public void loadDependency(@NotNull String url, @NotNull List<JarRelocation> relocation) throws Throwable {
        loadDependency(url, new File(defaultLibrary), relocation, null, true, false, true, Arrays.asList(DependencyScope.RUNTIME, DependencyScope.COMPILE));
    }

    public void loadDependency(@NotNull String url, boolean transitive, @NotNull List<JarRelocation> relocation) throws Throwable {
        loadDependency(url, new File(defaultLibrary), relocation, null, true, false, transitive, Arrays.asList(DependencyScope.RUNTIME, DependencyScope.COMPILE));
    }

    public void loadDependency(@NotNull String url, @NotNull File baseDir) throws Throwable {
        loadDependency(url, baseDir, null);
    }

    public void loadDependency(@NotNull String url, @NotNull File baseDir, @Nullable String repository) throws Throwable {
        loadDependency(url, baseDir, new ArrayList<>(), repository, true, false, true, Arrays.asList(DependencyScope.RUNTIME, DependencyScope.COMPILE));
    }

    public void loadDependency(@NotNull String url, @NotNull File baseDir, @NotNull List<JarRelocation> relocation, @Nullable String repository, boolean ignoreOptional, boolean ignoreException, boolean transitive, @NotNull List<DependencyScope> scope) throws Throwable {
        loadDependency(url, baseDir, relocation, repository, ignoreOptional, ignoreException, transitive, scope, true);
    }

    public void loadDependency(@NotNull String url, @NotNull File baseDir, @NotNull List<JarRelocation> relocation, @Nullable String repository, boolean ignoreOptional, boolean ignoreException, boolean transitive, @NotNull List<DependencyScope> scope, boolean external) throws Throwable {
        loadDependency(url, baseDir, relocation, repository, ignoreOptional, ignoreException, transitive, scope, external, new ArrayList<>());
    }

    public void loadDependency(@NotNull String url, @NotNull File baseDir, @NotNull List<JarRelocation> relocation, @Nullable String repository, boolean ignoreOptional, boolean ignoreException, boolean transitive, @NotNull List<DependencyScope> scope, boolean external, @NotNull List<String> excludes) throws Throwable {
        // 支持用户对源进行替换
        if (repository == null || repository.isEmpty()) {
            repository = defaultRepositoryCentral;
        } else if (PrimitiveSettings.RUNTIME_PROPERTIES.containsKey("repo-" + repository)) {
            repository = PrimitiveSettings.RUNTIME_PROPERTIES.getProperty("repo-" + repository);
        }
        // 使用 Aether 处理依赖
        if (isAetherFound) {
            // 非传递依赖的本地路径是确定的，热启动时无需为每个插件重复构建 Aether 依赖图。
            if (!transitive && !DependencySource.offline()) {
                Artifact artifact = new Artifact(url);
                File localFile = RuntimeCache.isShared()
                        ? LocalArtifactCache.find(artifact.findFile(null).getPath())
                        : artifact.findFile(new File(defaultLibrary));
                if (localFile != null && localFile.isFile()) {
                    AetherResolver.inject(localFile, relocation, external);
                    return;
                }
            }
            AetherResolver.of(repository).resolve(url, scope, transitive, ignoreOptional).forEach(file -> {
                try {
                    AetherResolver.inject(file, relocation, external);
                } catch (Throwable ex) {
                    if (!ignoreException) ex.printStackTrace();
                }
            });
        } else {
            loadDependencyLegacy(url, baseDir, relocation, repository, ignoreOptional, ignoreException, transitive, scope, external, excludes);
        }
    }

    void loadDependencyLegacy(@NotNull String url, @NotNull File baseDir, @NotNull List<JarRelocation> relocation, String repository, boolean ignoreOptional, boolean ignoreException, boolean transitive, @NotNull List<DependencyScope> scope, boolean external, @NotNull List<String> excludes) throws Throwable {
        Artifact artifact = new Artifact(url);
        DependencyDownloader downloader = new DependencyDownloader(baseDir, relocation);
        downloader.addRepository(new Repository(repository));
        downloader.setIgnoreOptional(ignoreOptional);
        downloader.setIgnoreException(ignoreException);
        downloader.setDependencyScopes(scope);
        downloader.setTransitive(transitive);
        downloader.setExcludes(excludes);
        Dependency dep = new Dependency(artifact.getGroupId(), artifact.getArtifactId(), artifact.getVersion(), DependencyScope.RUNTIME);
        dep.setType(artifact.getExtension());
        dep.setExternal(external);
        dep.setClassifier(artifact.getClassifier());
        // 非传递依赖只需检查并注入自身 JAR，无需额外读取和解析 POM。
        if (!transitive) {
            downloader.injectClasspath(Collections.singleton(dep));
            return;
        }
        if (DependencySource.offline() || (RuntimeCache.isShared() && RuntimeCache.isDefaultLibrary(baseDir))) {
            // 由下载器统一处理主构件和传递依赖的本地 POM，避免额外访问远程仓库。
            downloader.injectClasspath(downloader.loadDependency(downloader.getRepositories(), dep));
            return;
        }
        // 解析依赖
        String pomPath = String.format("%s/%s/%s/%s-%s.pom", artifact.getGroupId().replace('.', '/'), artifact.getArtifactId(), artifact.getVersion(), artifact.getArtifactId(), artifact.getVersion());
        File pomFile = new File(baseDir, pomPath);
        File pomFile1 = new File(pomFile.getPath() + ".sha1");
        boolean cached = PrimitiveIO.validation(pomFile, pomFile1);
        if (!cached) {
            PrimitiveIO.println(t("正在下载依赖 {0}:{1}:{2} {3}", "Downloading library {0}:{1}:{2} {3}"), artifact.getGroupId(), artifact.getArtifactId(), artifact.getVersion(), t("(传递模式)", "(transitive)"));
        }
        try (InputStream input = cached ? pomFile.toURI().toURL().openStream() : new URL(repository + "/" + pomPath).openStream()) {
            downloader.loadDependencyFromInputStream(input);
        } catch (IOException ex) {
            throw PrimitiveIO.sanitizedFailure("无法读取依赖描述 " + dep, ex);
        }
        // 加载自身
        downloader.injectClasspath(downloader.loadDependency(downloader.getRepositories(), dep));
    }

    /**
     * 从本地文件中加载依赖
     */
    public void loadFromLocalFile(URL url) throws Throwable {
        if (url == null) {
            return;
        }
        if (DependencySource.offline() && !isLocal(url)) throw DependencySource.missing("taboolib:dependency.json");
        String json;
        try (InputStream inputStream = url.openStream()) {
            json = PrimitiveIO.readFully(inputStream, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            if (DependencySource.offline()) throw DependencySource.missing("taboolib:dependency.json");
            throw ex;
        }
        loadFromJson(json);
    }

    /** 带主机名的文件地址可能通过网络打开，压缩包也要验证内层地址。 */
    static boolean isLocal(URL url) {
        try {
            URI uri = url.toURI();
            if ("jar".equalsIgnoreCase(uri.getScheme())) {
                String archive = uri.getRawSchemeSpecificPart();
                int entry = archive.indexOf("!/");
                if (entry < 0) return false;
                uri = new URI(archive.substring(0, entry));
            }
            String path = uri.getPath();
            return "file".equalsIgnoreCase(uri.getScheme()) && uri.getRawAuthority() == null
                    && path != null && path.startsWith("/") && !path.startsWith("//") && path.indexOf('\\') < 0;
        } catch (URISyntaxException ignored) {
            return false;
        }
    }

    /**
     * 读取 JSON 字符串并根据格式加载依赖
     */
    public void loadFromJson(String json) throws Throwable {
        //noinspection deprecation
        JsonElement parsed = new JsonParser().parse(json);
        if (!parsed.isJsonArray()) return;
        JsonArray array = parsed.getAsJsonArray();
        for (JsonElement element : array) {
            JsonObject object = element.getAsJsonObject();
            // 获取检查条件
            List<String> test = new ArrayList<>();
            for (JsonElement testElement : array(object, "test")) {
                test.add(testElement.getAsString());
            }
            if (!test.isEmpty() && test.stream().allMatch(this::test)) {
                continue;
            }
            // 获取依赖信息
            String value = object.get("value").getAsString();
            String repository = find(object, "repository", defaultRepositoryCentral);
            boolean transitive = find(object, "transitive");
            boolean ignoreOptional = find(object, "ignoreOptional");
            boolean ignoreException = find(object, "ignoreException");
            boolean external = find(object, "external");
            // 读取依赖范围
            List<DependencyScope> scopes = new ArrayList<>();
            for (JsonElement scope : array(object, "scopes")) {
                scopes.add(DependencyScope.valueOf(scope.getAsString().toUpperCase()));
            }
            // 读取重定向规则
            List<JarRelocation> relocation = new ArrayList<>();
            JsonArray relocate = array(object, "relocate");
            for (int i = 0; i + 1 < relocate.size(); i += 2) {
                relocation.add(new JarRelocation(relocate.get(i).getAsString(), relocate.get(i + 1).getAsString()));
            }
            List<String> excludes = new ArrayList<>();
            array(object, "excludes").forEach((e) -> excludes.add(e.getAsString()));
            // 加载依赖
            loadDependency(value, new File(defaultLibrary), relocation, repository, ignoreOptional, ignoreException, transitive, scopes, external, excludes);
        }
    }

    boolean test(String path) {
        String test = path.startsWith("!") ? path.substring(1) : path;
        return !test.isEmpty() && ClassAppender.isExists(test);
    }

    String find(JsonObject object, String key, String def) {
        return object.has(key) ? object.get(key).getAsString() : def;
    }

    boolean find(JsonObject object, String key) {
        return object.has(key) && object.get(key).getAsBoolean();
    }

    JsonArray array(JsonObject object, String key) {
        return object.has(key) ? object.getAsJsonArray(key) : new JsonArray();
    }
}
