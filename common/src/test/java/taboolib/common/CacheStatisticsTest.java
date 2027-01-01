package taboolib.common;

import org.junit.jupiter.api.Test;

import java.io.File;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.Arrays;
import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CacheStatisticsTest {

    private static final String EMPTY = "依赖缓存统计（共享模式，单位 JAR） Maven 命中 0，Gradle 命中 0，共享重定位命中 0，远程下载 0";
    private static final String SUMMARY = "依赖缓存统计（共享模式，单位 JAR） Maven 命中 1，Gradle 命中 1，共享重定位命中 1，远程下载 1";

    @Test
    void 消费者不提前结束统计且启动完成后不再记录() throws Exception {
        assertEquals(Arrays.asList(EMPTY, 0, 1, SUMMARY, 1, SUMMARY), run(false));
    }

    @Test
    void 独立应用在启用后结束统计() throws Exception {
        assertEquals(Arrays.asList(EMPTY, 0, 1, SUMMARY, 1, SUMMARY), run(true));
    }

    // 用新的框架加载器隔离每次启动，直接检查内存中的快照，不拦截控制台输出。
    private Object run(boolean application) throws Exception {
        URL[] urls = {location(TabooLib.class), location(Fixture.class), location(kotlin.Lazy.class)};
        try (URLClassLoader loader = new URLClassLoader(urls, ClassLoader.getSystemClassLoader().getParent())) {
            return loader.loadClass(Fixture.class.getName()).getMethod("run", boolean.class).invoke(null, application);
        }
    }

    private static URL location(Class<?> type) {
        return type.getProtectionDomain().getCodeSource().getLocation();
    }

    public static class Fixture {

        public static List<Object> run(boolean application) {
            TabooLibContext first = TabooLibContext.claim("启动入口", null, application ? null : new Object());
            if (!application) {
                TabooLibContext consumer = TabooLibContext.claim("共享消费者", null, new Object());
                TabooLibContext previous = TabooLibContext.bind(consumer);
                try {
                    TabooLib.lifeCycle(LifeCycle.ACTIVE);
                } finally {
                    TabooLibContext.unbind(previous);
                }
            }
            TabooLibContext previous = TabooLibContext.bind(first);
            try {
                if (!application) TabooLib.lifeCycle(LifeCycle.ENABLE);
                File maven = new File("个人目录/内部依赖.jar");
                File gradle = new File("私有目录/分类器.jar");
                CacheStatistics.candidate(maven, true);
                CacheStatistics.candidate(gradle, false);
                CacheStatistics.remote("file:///local/", "ignored.jar");
                CacheStatistics.remote("https://example.invalid/", "ignored.pom");
                CacheStatistics.remote("https://example.invalid/", "ignored.jar.sha1");
                String initial = CacheStatistics.snapshot();
                int before = CacheStatistics.remoteDownloads();
                IntStream.range(0, 32).parallel().forEach(i -> {
                    CacheStatistics.candidate(maven, true);
                    CacheStatistics.used(maven);
                    CacheStatistics.used(gradle);
                    CacheStatistics.remote("https://example.invalid/repo-" + i, "private/example.jar");
                    CacheStatistics.relocated(new File("shared/private.jar"), true);
                });
                int during = CacheStatistics.remoteDownloads();
                TabooLib.lifeCycle(application ? LifeCycle.ENABLE : LifeCycle.ACTIVE);
                String finished = CacheStatistics.snapshot();
                CacheStatistics.remote("https://example.invalid/", "after.jar");
                return Arrays.asList(initial, before, during, finished, CacheStatistics.remoteDownloads(), CacheStatistics.snapshot());
            } finally {
                TabooLibContext.unbind(previous);
            }
        }
    }
}
