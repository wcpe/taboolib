package taboolib.common.env.legacy;

import org.jetbrains.annotations.Nullable;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.SAXException;
import taboolib.common.ClassAppender;
import taboolib.common.DependencySource;
import taboolib.common.LocalArtifactCache;
import taboolib.common.PrimitiveIO;
import taboolib.common.PrimitiveSettings;
import taboolib.common.RuntimeCache;
import taboolib.common.TabooLib;
import taboolib.common.env.DependencyRelocator;
import taboolib.common.env.DependencyScope;
import taboolib.common.env.DependencyStatistics;
import taboolib.common.env.JarRelocation;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.text.ParseException;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;

import static taboolib.common.PrimitiveIO.t;

/**
 * 包含所有需要下载和注入依赖项到类路径的方法的类。
 *
 * @author Zach Deibert, sky
 * @since 1.0.0
 */
@SuppressWarnings("UnusedReturnValue")
public class DependencyDownloader extends AbstractXmlParser {

    /**
     * 已注入的依赖
     */
    private static final Map<Dependency, Set<ClassLoader>> injectedDependencies = new ConcurrentHashMap<>();

    /**
     * 已下载的依赖
     */
    private static final Set<Dependency> downloadedDependencies = new CopyOnWriteArraySet<>();

    /**
     * 仓库
     */
    private final Set<Repository> repositories = new CopyOnWriteArraySet<>();

    /**
     * 重定向规则
     */
    private final Set<JarRelocation> relocation = new CopyOnWriteArraySet<>();

    /**
     * 本地依赖目录
     */
    private final File baseDir;

    // 同一棵依赖树内保留实际来源，注入时不再按坐标推测文件位置。
    private final Map<Dependency, File> resolvedJars = new ConcurrentHashMap<>();
    private final Set<Dependency> visited = new HashSet<>();

    /**
     * 依赖范围
     */
    private List<DependencyScope> dependencyScopes = Arrays.asList(DependencyScope.RUNTIME, DependencyScope.COMPILE);

    /**
     * 忽略可选依赖
     */
    private boolean ignoreOptional = true;

    /**
     * 忽略异常
     */
    private boolean ignoreException = false;

    /**
     * 是否传递依赖
     */
    private boolean isTransitive = true;

    /**
     * 过滤指定内容
     */
    private List<String> excludes = new ArrayList<>();

    public DependencyDownloader(@Nullable File baseDir) {
        this.baseDir = baseDir;
    }

    public DependencyDownloader(@Nullable File baseDir, @Nullable List<JarRelocation> relocation) {
        this.baseDir = baseDir;
        if (relocation != null) {
            for (JarRelocation rel : relocation) {
                if (rel != null) {
                    this.relocation.add(rel);
                }
            }
        }
    }

    private boolean useSharedCache() {
        return RuntimeCache.isShared() && RuntimeCache.isDefaultLibrary(baseDir);
    }

    private File resolveFile(Collection<Repository> sources, Dependency dep, String ext) throws IOException {
        if (DependencySource.offline()) {
            String path = dep.path(ext);
            if (useSharedCache()) {
                File seed = LocalArtifactCache.find(path);
                if (seed != null) return seed;
                for (Repository source : sources) {
                    File local = LocalArtifactCache.findIn(source.cacheDirectory(), path);
                    if (local != null) return local;
                }
            } else if (baseDir != null) {
                File local = LocalArtifactCache.findIn(baseDir, path);
                if (local != null) return local;
            }
            throw DependencySource.missing(dep + ":" + ext);
        }
        File cached = LocalArtifactCache.find(dep.path(ext));
        if (cached != null) {
            return cached;
        }
        IOException failure = new IOException("无法解析依赖 " + dep);
        for (Repository source : sources) {
            try {
                return source.resolve(dep, ext);
            } catch (IOException e) {
                failure.addSuppressed(PrimitiveIO.sanitizedFailure("仓库读取失败", e));
            }
        }
        throw failure;
    }

    private synchronized Set<Dependency> loadShared(Collection<Repository> sources, Dependency dep) throws IOException {
        if (excludes.contains(dep.getGroupId() + ":" + dep.getArtifactId())) {
            return Collections.emptySet();
        }
        dep.checkVersion(sources, sources.iterator().next().cacheDirectory());
        // 同一依赖图内只解析一次重复节点，根节点退出后允许重试和切换仓库。
        boolean root = visited.isEmpty();
        if (!visited.add(dep)) {
            return Collections.emptySet();
        }
        try {
            Set<Dependency> result = new LinkedHashSet<>();
            if (dep.getType().equals("jar")) {
                resolvedJars.put(dep, resolveFile(sources, dep, "jar"));
                result.add(dep);
            }
            if (isTransitive) {
                File pom = resolveFile(sources, dep, "pom");
                try (InputStream input = Files.newInputStream(pom.toPath())) {
                    result.addAll(loadDependencyFromInputStream(input));
                }
            }
            return result;
        } finally {
            if (root) {
                visited.clear();
            }
        }
    }

    /**
     * 将一组依赖项注入到类路径中
     */
    public void injectClasspath(Set<Dependency> dependencies) throws Throwable {
        for (Dependency dep : dependencies) {
            // 非传递依赖可能直接进入注入流程，先确定版本再按坐标定位和去重。
            if (dep.getVersion() == null) {
                if (repositories.isEmpty()) {
                    throw new IOException("未配置依赖仓库 " + dep);
                }
                dep.checkVersion(repositories, useSharedCache() ? repositories.iterator().next().cacheDirectory() : baseDir);
            }
            // 如果已经注入过了，就跳过
            Set<ClassLoader> injectedDependencyClassLoaders = injectedDependencies.get(dep);
            if (injectedDependencyClassLoaders != null && injectedDependencyClassLoaders.contains(ClassAppender.getClassLoader())) {
                continue;
            }
            File file;
            try {
                if (DependencySource.offline() || useSharedCache()) {
                    file = resolvedJars.get(dep);
                    if (file == null || !file.isFile()) {
                        file = resolveFile(repositories, dep, "jar");
                    }
                } else {
                    file = dep.findFile(baseDir, "jar");
                    if (!file.exists()) {
                        loadDependency(repositories, dep);
                    }
                }
            } catch (IOException e) {
                TabooLib.setStopped(true);
                throw new IllegalStateException("无法加载依赖 " + dep, e);
            }
            PrimitiveIO.println(t("加载依赖 {0}:{1}:{2}", "Loading library {0}:{1}:{2}"),
                    dep.getGroupId(), dep.getArtifactId(), dep.getVersion());
            File jar = file;
            if (!relocation.isEmpty()) {
                try {
                    jar = DependencyRelocator.relocate(file, relocation);
                } catch (IOException e) {
                    throw new IllegalStateException("无法重定位依赖 " + dep, PrimitiveIO.sanitizedFailure("重定位失败", e));
                }
            }
            ClassLoader loader = ClassAppender.addPath(jar.toPath(), PrimitiveSettings.IS_ISOLATED_MODE, dep.isExternal());
            DependencyStatistics.used(file);
            injectedDependencies.computeIfAbsent(dep, dependency -> ConcurrentHashMap.newKeySet()).add(loader);
        }
    }

    /**
     * 解析单个依赖及其传递依赖，允许复用构建工具已有的文件。
     */
    public Set<Dependency> loadDependency(Collection<Repository> repositories, Dependency dependency) throws IOException {
        // 未指定仓库
        if (repositories.isEmpty()) {
            throw new IllegalArgumentException("No repositories specified");
        }
        if (DependencySource.offline() || useSharedCache()) {
            return loadShared(repositories, dependency);
        }
        // 检查依赖版本
        dependency.checkVersion(repositories, baseDir);
        // 如果已经下载过了，就直接返回
        if (downloadedDependencies.contains(dependency)) {
            Set<Dependency> singleton = new HashSet<>();
            singleton.add(dependency);
            return singleton;
        }
        if (excludes.contains(dependency.getGroupId() + ":" + dependency.getArtifactId())) {
            return new HashSet<>();
        }
        // 获取依赖项的 pom 文件和 jar 文件
        File pom = dependency.findFile(baseDir, "pom");
        File pom1 = new File(pom.getPath() + ".sha1");
        File jar = dependency.findFile(baseDir, "jar");
        File jar1 = new File(jar.getPath() + ".sha1");
        Set<Dependency> downloaded = new HashSet<>();
        // 如果类型为 Type 才会下载自己
        if (dependency.getType().equals("jar")) {
            downloaded.add(dependency);
        }
        // 检查文件的完整性
        if (PrimitiveIO.validation(pom, pom1) && PrimitiveIO.validation(jar, jar1)) {
            // 加载依赖项
            downloadedDependencies.add(dependency);
            if (pom.exists()) {
                downloaded.addAll(loadDependencyFromInputStream(pom.toURI().toURL().openStream()));
            }
            return downloaded;
        }
        // 创建所在目录
        pom.getParentFile().mkdirs();
        // 下载文件
        IOException e = null;
        for (Repository repo : repositories) {
            try {
                repo.downloadFile(dependency, pom);
                repo.downloadFile(dependency, jar);
                e = null;
                break;
            } catch (Exception ex) {
                e = PrimitiveIO.sanitizedFailure("无法下载依赖 " + dependency, ex);
            }
        }
        // 如果存在异常，则抛出
        if (e != null) {
            throw e;
        }
        return downloaded;
    }

    /**
     * 解析依赖列表及其传递依赖。
     */
    public Set<Dependency> loadDependency(List<Repository> repositories, List<Dependency> dependencies) throws IOException {
        if (!DependencySource.offline() && !useSharedCache()) {
            baseDir.mkdirs();
        }
        Set<Dependency> downloaded = new HashSet<>();
        for (Dependency dep : dependencies) {
            downloaded.addAll(loadDependency(repositories, dep));
        }
        return downloaded;
    }

    /**
     * 下载 pom 中指定的所有依赖项
     */
    public Set<Dependency> loadDependencyFromPom(Document pom, List<DependencyScope> scopes) throws IOException {
        List<Dependency> dependencies = new ArrayList<>();
        Set<DependencyScope> scopeSet = new HashSet<>(scopes);
        NodeList nodes = pom.getDocumentElement().getChildNodes();
        List<Repository> repos = new ArrayList<>(repositories);
        if (repos.isEmpty()) {
            repos.add(new Repository());
        }
        try {
            for (int i = 0; i < nodes.getLength(); ++i) {
                Node node = nodes.item(i);
                if (node.getNodeName().equals("repositories")) {
                    nodes = ((Element) node).getElementsByTagName("repository");
                    for (i = 0; i < nodes.getLength(); ++i) {
                        Element e = (Element) nodes.item(i);
                        repos.add(new Repository(e));
                    }
                    break;
                }
            }
        } catch (ParseException ex) {
            throw new IOException("Unable to parse repositories", ex);
        }
        if (isTransitive) {
            nodes = pom.getElementsByTagName("dependency");
            try {
                for (int i = 0; i < nodes.getLength(); ++i) {
                    // 只解析 project/dependencies，不能把版本管理、构建插件或未启用配置的依赖加入运行时。
                    Element element = (Element) nodes.item(i);
                    Node parent = element.getParentNode();
                    if (!"dependencies".equals(parent.getNodeName()) || parent.getParentNode() != pom.getDocumentElement()) {
                        continue;
                    }
                    if (ignoreOptional && find("optional", element, "false").equals("true")) {
                        continue;
                    }
                    Dependency dep = new Dependency(element);
                    if (scopeSet.contains(dep.getScope())) {
                        dependencies.add(dep);
                    }
                }
            } catch (ParseException ex) {
                if (!ignoreException) {
                    throw new IOException("Unable to parse dependencies", ex);
                }
            }
        }
        return loadDependency(repos, dependencies);
    }

    /**
     * 下载 pom 中指定的所有依赖项
     */
    public Set<Dependency> loadDependencyFromInputStream(InputStream pom) throws IOException {
        return loadDependencyFromInputStream(pom, dependencyScopes);
    }

    /**
     * 下载 pom 中指定的所有依赖项
     */
    public Set<Dependency> loadDependencyFromInputStream(InputStream pom, List<DependencyScope> scopes) throws IOException {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/validation", false);
            factory.setFeature("http://apache.org/xml/features/nonvalidating/load-dtd-grammar", false);
            factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
            DocumentBuilder builder = factory.newDocumentBuilder();
            Document xml = builder.parse(pom);
            return loadDependencyFromPom(xml, scopes);
        } catch (ParserConfigurationException ex) {
            throw new IOException("Unable to load pom.xml parser", ex);
        } catch (SAXException ex) {
            throw new IOException("Unable to parse pom.xml", ex);
        }
    }

    public void addRepository(Repository repository) {
        repositories.add(repository);
    }

    public File getBaseDir() {
        return baseDir;
    }

    public List<DependencyScope> getDependencyScopes() {
        return dependencyScopes;
    }

    public DependencyDownloader setDependencyScopes(List<DependencyScope> dependencyScopes) {
        this.dependencyScopes = dependencyScopes;
        return this;
    }

    public Map<Dependency, Set<ClassLoader>> getInjectedDependencies() {
        return injectedDependencies;
    }

    public Set<Repository> getRepositories() {
        return repositories;
    }

    public boolean isIgnoreOptional() {
        return ignoreOptional;
    }

    public DependencyDownloader setIgnoreOptional(boolean ignoreOptional) {
        this.ignoreOptional = ignoreOptional;
        return this;
    }

    public DependencyDownloader setIgnoreException(boolean ignoreException) {
        this.ignoreException = ignoreException;
        return this;
    }

    public Set<JarRelocation> getRelocation() {
        return relocation;
    }

    public boolean isTransitive() {
        return isTransitive;
    }

    public void setTransitive(boolean transitive) {
        isTransitive = transitive;
    }

    public List<String> getExcludes() {
        return excludes;
    }

    public void setExcludes(List<String> excludes) {
        this.excludes = excludes;
    }
}
