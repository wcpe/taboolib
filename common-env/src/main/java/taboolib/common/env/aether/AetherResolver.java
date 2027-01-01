package taboolib.common.env.aether;

import com.google.common.collect.Maps;
import com.google.common.collect.Sets;
import org.apache.maven.repository.internal.MavenRepositorySystemUtils;
import org.eclipse.aether.DefaultRepositorySystemSession;
import org.eclipse.aether.RepositorySystem;
import org.eclipse.aether.artifact.Artifact;
import org.eclipse.aether.artifact.DefaultArtifact;
import org.eclipse.aether.collection.CollectRequest;
import org.eclipse.aether.connector.basic.BasicRepositoryConnectorFactory;
import org.eclipse.aether.graph.Dependency;
import org.eclipse.aether.graph.DependencyFilter;
import org.eclipse.aether.graph.DependencyNode;
import org.eclipse.aether.impl.DefaultServiceLocator;
import org.eclipse.aether.repository.LocalRepository;
import org.eclipse.aether.repository.RemoteRepository;
import org.eclipse.aether.repository.WorkspaceReader;
import org.eclipse.aether.repository.WorkspaceRepository;
import org.eclipse.aether.resolution.ArtifactRequest;
import org.eclipse.aether.resolution.ArtifactResolutionException;
import org.eclipse.aether.resolution.DependencyRequest;
import org.eclipse.aether.resolution.DependencyResolutionException;
import org.eclipse.aether.resolution.DependencyResult;
import org.eclipse.aether.spi.connector.RepositoryConnectorFactory;
import org.eclipse.aether.spi.connector.transport.TransporterFactory;
import org.eclipse.aether.transfer.AbstractTransferListener;
import org.eclipse.aether.transfer.TransferEvent;
import org.eclipse.aether.transport.http.HttpTransporterFactory;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import taboolib.common.ClassAppender;
import taboolib.common.DependencySource;
import taboolib.common.LocalArtifactCache;
import taboolib.common.PrimitiveIO;
import taboolib.common.PrimitiveSettings;
import taboolib.common.RuntimeCache;
import taboolib.common.env.DependencyRelocator;
import taboolib.common.env.DependencyScope;
import taboolib.common.env.DependencyStatistics;
import taboolib.common.env.JarRelocation;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static taboolib.common.PrimitiveIO.t;

/**
 * @author md_5, sky
 * @since 2024/7/20 20:31
 */
@SuppressWarnings("deprecation")
public class AetherResolver {

    private static final Map<String, AetherResolver> resolverMap = Maps.newConcurrentMap();
    private static final Set<String> injectedDependencies = Sets.newConcurrentHashSet();

    private final RepositorySystem repository;
    private final DefaultRepositorySystemSession session;
    private final List<RemoteRepository> repositories;
    private final File sharedRepository;

    AetherResolver(RepositorySystem repository, DefaultRepositorySystemSession session, List<RemoteRepository> repositories) {
        this.repository = repository;
        this.session = session;
        this.repositories = repositories;
        this.sharedRepository = null;
    }

    public AetherResolver(String repo) {
        this.repository = createRepositorySystem();
        this.session = MavenRepositorySystemUtils.newSession();
        this.session.setChecksumPolicy("fail");
        if (DependencySource.offline()) this.session.setOffline(true);
        this.sharedRepository = RuntimeCache.isShared() ? new File(RuntimeCache.repository(repo), "aether") : null;
        LocalRepository local = new LocalRepository(sharedRepository == null ? instanceRepository() : sharedRepository);
        this.session.setLocalRepositoryManager(this.repository.newLocalRepositoryManager(this.session, local));
        if (sharedRepository != null || DependencySource.offline()) {
            // 构建工具仓库只作为只读工作区。解析器的下载、更新记录和失败标记仍写入自己的仓库。
            this.session.setWorkspaceReader(new WorkspaceReader() {
                private final WorkspaceRepository workspace = new WorkspaceRepository();

                @Override
                public WorkspaceRepository getRepository() {
                    return workspace;
                }

                @Override
                public File findArtifact(Artifact artifact) {
                    if (DependencySource.offline()) {
                        String path = session.getLocalRepositoryManager().getPathForLocalArtifact(artifact);
                        File file = sharedRepository == null ? null : LocalArtifactCache.find(path);
                        if (file == null) file = LocalArtifactCache.findIn(local.getBasedir(), path);
                        // 不允许解析器在 POM 缺失时把传递图静默降为单包，也不再尝试未校验的本地文件。
                        if (file == null || artifact.isSnapshot()) throw DependencySource.missing(artifact.toString());
                        return file;
                    }
                    if (artifact.isSnapshot()) {
                        return null;
                    }
                    return LocalArtifactCache.find(session.getLocalRepositoryManager().getPathForLocalArtifact(artifact));
                }

                @Override
                public List<String> findVersions(Artifact artifact) {
                    // 不根据构建机的缓存猜测动态版本。
                    return Collections.emptyList();
                }
            });
        }
        this.session.setTransferListener(new AbstractTransferListener() {
            @Override
            public void transferStarted(@NotNull TransferEvent event) {
                // 只显示文件名，仓库地址可能包含凭据或本机用户目录。
                PrimitiveIO.println(t("正在下载 {0}", "Downloading {0}"), new File(event.getResource().getResourceName()).getName());
            }

            @Override
            public void transferSucceeded(@NotNull TransferEvent event) {
                // 只记完整下载。开始、校验重试及仅探测文件是否存在均不算成功。
                if (event.getRequestType() == TransferEvent.RequestType.GET) {
                    DependencyStatistics.remote(event.getResource().getRepositoryUrl(), event.getResource().getResourceName());
                }
            }
        });
        this.session.setReadOnly();
        this.repositories = this.repository.newResolutionRepositories(this.session, Collections.singletonList(
                new RemoteRepository.Builder("central", "default", repo).build()
        ));
    }

    /**
     * 创建依赖解析系统，兼容新旧两代服务端自带的 Maven Resolver。
     *
     * <p>Maven 3.10（对应 maven-resolver 2）移除了 {@code MavenRepositorySystemUtils.newServiceLocator()}，
     * 而 BungeeCord 等平台升级后会直接带走服务端内置的解析库，旧调用方式将在运行期抛出
     * {@code NoSuchMethodError}。因此这里改为优先使用新版的 {@code RepositorySystemSupplier}
     * （由 maven-resolver-provider 提供，旧版不存在），不存在时回退到旧版 ServiceLocator。
     *
     * <p>新版分支必须使用反射：本项目编译期依赖为 resolver 1.x，无法直接引用新版专有类型。
     * 旧版分支拆分为独立方法，保证在 resolver 2 环境下该方法体不会被链接执行。
     */
    private static RepositorySystem createRepositorySystem() {
        try {
            Class<?> supplierClass = Class.forName("org.apache.maven.repository.supplier.RepositorySystemSupplier");
            Object supplier = supplierClass.getConstructor().newInstance();
            return (RepositorySystem) supplierClass.getMethod("get").invoke(supplier);
        } catch (ClassNotFoundException ignored) {
            // 旧版服务端不提供该类，回退到 Legacy 分支
        } catch (Throwable ignored) {
            // 类存在但构建失败（依赖缺失等），同样回退到 Legacy 分支
        }
        return createLegacyRepositorySystem();
    }

    /**
     * 旧版依赖解析系统（maven-resolver 1.x）。
     *
     * <p>注意：本方法含有对 {@code newServiceLocator()} 的调用，在 resolver 2 环境下该符号无法解析。
     * JVM 仅在方法实际执行时才链接调用点，因此只要 {@link #createRepositorySystem()} 走了新版分支，
     * 本方法不会被触发。
     */
    @SuppressWarnings("deprecation")
    private static RepositorySystem createLegacyRepositorySystem() {
        DefaultServiceLocator locator = MavenRepositorySystemUtils.newServiceLocator();
        locator.addService(RepositoryConnectorFactory.class, BasicRepositoryConnectorFactory.class);
        locator.addService(TransporterFactory.class, HttpTransporterFactory.class);
        return locator.getService(RepositorySystem.class);
    }

    public List<File> resolve(@NotNull String library, List<DependencyScope> scope, boolean isTransitive, boolean ignoreOptional) {
        DefaultArtifact artifact = new DefaultArtifact(library);
        if (sharedRepository == null || DependencySource.offline()) {
            return resolveArtifacts(artifact, scope, isTransitive, ignoreOptional);
        }
        try {
            // 不同根依赖的传递图可能写入同一文件，按解析器的可写仓库协调多个服务端。
            return RuntimeCache.withLock(sharedRepository, () -> resolveArtifacts(artifact, scope, isTransitive, ignoreOptional));
        } catch (IOException ex) {
            throw new RuntimeException("依赖解析失败：" + library, PrimitiveIO.sanitizedFailure("无法访问缓存锁", ex));
        }
    }

    private List<File> resolveArtifacts(DefaultArtifact artifact, List<DependencyScope> scope, boolean isTransitive, boolean ignoreOptional) {
        try {
            // 依赖过滤器在收集依赖图之后生效。单包请求直接解析构件，避免读取无关的父 POM。
            if (!isTransitive) {
                ArtifactRequest request = new ArtifactRequest(artifact, repositories, null);
                return Collections.singletonList(repository.resolveArtifact(session, request).getArtifact().getFile());
            }
            DependencyRequest request = getDependencyRequest(new Dependency(artifact, null), scope, ignoreOptional);
            DependencyResult result = repository.resolveDependencies(session, request);
            return result.getArtifactResults().stream().map(it -> it.getArtifact().getFile()).collect(Collectors.toList());
        } catch (ArtifactResolutionException | DependencyResolutionException ex) {
            if (DependencySource.offline()) throw DependencySource.missing(artifact.toString());
            // 解析器会将远端地址、认证信息和缓存路径放进异常链，不能原样交给上层打印。
            throw new RuntimeException("依赖解析失败：" + artifact, PrimitiveIO.sanitizedFailure("仓库解析异常", ex));
        }
    }

    private @NotNull DependencyRequest getDependencyRequest(Dependency dependency, List<DependencyScope> scope, boolean ignoreOptional) {
        return new DependencyRequest(new CollectRequest(dependency, null, repositories), new DependencyFilter() {
            boolean self = true;

            @Override
            public boolean accept(DependencyNode node, List<DependencyNode> parents) {
                // 选定的主依赖必被加载
                if (self) {
                    self = false;
                    return true;
                }
                // 忽略可选依赖
                if (ignoreOptional && node.getDependency().isOptional()) return false;
                // 依赖作用域过滤
                for (DependencyScope s : scope) {
                    if (s.name().equalsIgnoreCase(node.getDependency().getScope())) return true;
                }
                return false;
            }
        });
    }

    public static AetherResolver of(@NotNull String repository) {
        return resolverMap.computeIfAbsent(repository, AetherResolver::new);
    }

    private static File instanceRepository() {
        // 默认模式延续原解析器路径，显式策略遵循实例配置的预热目录。
        return new File(DependencySource.CURRENT == DependencySource.DEFAULT ? "libraries" : PrimitiveSettings.FILE_LIBS);
    }

    /** Gradle 在版本后多一层摘要目录，不能再按固定父目录层数识别不同版本的同一模块。 */
    static String moduleId(File file) {
        if (RuntimeCache.isShared()) {
            Path root = new File(PrimitiveSettings.FILE_LIBS).toPath();
            Path path = file.toPath().toAbsolutePath().normalize();
            if (path.startsWith(root)) {
                Path relative = root.relativize(path);
                if (relative.getNameCount() >= 6 && relative.getName(1).toString().equals("aether")) {
                    return LocalArtifactCache.mavenModuleId(root.resolve(relative.subpath(0, 2)).toFile(), file);
                }
            }
            String module = LocalArtifactCache.moduleId(file);
            if (module != null) return module;
        } else {
            String module = LocalArtifactCache.mavenModuleId(instanceRepository(), file);
            if (module != null) return module;
        }
        return file.getAbsoluteFile().getParentFile().getParentFile().getPath();
    }

    public static @Nullable ClassLoader inject(@NotNull File file, @Nullable List<JarRelocation> relocation, boolean isExternal) throws Throwable {
        String id = moduleId(file)
                + ":" + System.identityHashCode(ClassAppender.getClassLoader()) // 区分每个插件的目标类加载器
                + ":" + (relocation != null ? relocation.hashCode() : 0); // 区分不同的重定向规则
        if (!injectedDependencies.add(id)) return null;
        try {
            File jar = relocation == null || relocation.isEmpty() ? file : DependencyRelocator.relocate(file, relocation);
            ClassLoader loader = ClassAppender.addPath(jar.toPath(), PrimitiveSettings.IS_ISOLATED_MODE, isExternal);
            DependencyStatistics.used(file);
            return loader;
        } catch (Throwable e) {
            // 尚未注入，允许修复源文件后在同一加载器重试。
            injectedDependencies.remove(id);
            if (e instanceof IOException) {
                throw new IllegalStateException("无法注入依赖 " + file.getName(), PrimitiveIO.sanitizedFailure("注入失败", e));
            }
            throw e;
        }
    }
}
