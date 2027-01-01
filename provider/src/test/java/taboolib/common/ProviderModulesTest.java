package taboolib.common;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import taboolib.common.platform.Platform;

import java.io.File;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class ProviderModulesTest {

    @TempDir
    Path cache;

    @Test
    @DisplayName("同一份提供者仅加载并登记当前平台的补充模块")
    void loadsOnlyCurrentPlatform() throws Exception {
        URL artifact = new File(System.getProperty("taboolib.provider.jar")).toURI().toURL();
        for (Platform platform : Platform.minecraft()) {
            // 独立加载最终构件，防止测试类路径中的框架类或上个平台的静态状态干扰结果。
            try (URLClassLoader loader = new URLClassLoader(new URL[]{artifact}, ClassLoader.getSystemClassLoader().getParent())) {
                Method load = loader.loadClass("taboolib.common.ProviderModules").getDeclaredMethod("load", String.class, Path.class);
                Method bundled = loader.loadClass("taboolib.common.PrimitiveLoader").getDeclaredMethod("isBundledModule", String.class);
                load.setAccessible(true);
                bundled.setAccessible(true);
                assertEquals(false, bundled.invoke(null, "bukkit-nms"));
                assertEquals(false, bundled.invoke(null, "incision"));
                assertEquals(true, bundled.invoke(null, "common-reflex"));
                assertSame(loader, loader.loadClass("taboolib.library.reflex.Reflex").getClassLoader());
                assertSame(loader, loader.loadClass("taboolib.library.reflex.ClassAnalyser").getClassLoader());
                load.invoke(null, platform.name(), cache);

                boolean bukkit = platform == Platform.BUKKIT;
                boolean velocity = platform == Platform.VELOCITY;
                assertEquals(true, bundled.invoke(null, "basic-configuration"));
                assertEquals(true, bundled.invoke(null, "platform-" + platform.key().toLowerCase(java.util.Locale.ROOT)));
                assertEquals(bukkit, bundled.invoke(null, "bukkit-nms"));
                assertEquals(bukkit, bundled.invoke(null, "minecraft-kether"));
                assertEquals(velocity, bundled.invoke(null, "incision"));
                assertEquals(bukkit, loader.getResource("mapping.json") != null);
                assertEquals(bukkit, loader.getResource("taboolib/module/nms/MeteorReflection.class") != null);
                assertEquals(velocity, loader.getResource("taboolib/module/incision/IncisionBootstrap.class") != null);
            }
        }
    }

    @Test
    @DisplayName("同一提供者只补全一次模块，重载后的新提供者必须重新确认可用性")
    void checksSupplementedModulesPerProviderLoader() throws Exception {
        URL artifact = new File(System.getProperty("taboolib.provider.jar")).toURI().toURL();
        Path metadata = Files.createDirectories(cache.resolve("META-INF/taboolib"));
        writeProperty(metadata.resolve("env.properties"), "file-libs", cache.toString());
        writeProperty(metadata.resolve("version.properties"), "taboolib", "1");
        Path module = Files.createDirectories(cache.resolve("top/wcpe/taboolib/test-module/1")).resolve("test-module-1.jar");
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(module))) {
            // 只声明一个探针，实际类由提供者提供。
            out.putNextEntry(new JarEntry("taboolib/common/OpenAPI.class"));
            out.closeEntry();
        }
        for (int generation = 0; generation < 2; generation++) {
            try (URLClassLoader loader = new URLClassLoader(new URL[]{cache.toUri().toURL(), artifact}, ClassLoader.getSystemClassLoader().getParent())) {
                Method ensure = loader.loadClass("taboolib.common.PrimitiveLoader")
                        .getDeclaredMethod("ensureSingleModule", String.class, String.class, ClassLoader.class);
                ensure.setAccessible(true);
                AtomicInteger probes = new AtomicInteger();
                for (String plugin : new String[]{"消费者甲", "消费者乙"}) {
                    ClassLoader consumer = new ClassLoader(loader) {
                        @Override
                        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                            if (name.equals("taboolib.common.OpenAPI")) probes.incrementAndGet();
                            return super.loadClass(name, resolve);
                        }
                    };
                    ensure.invoke(null, "test-module", plugin, consumer);
                }
                assertEquals(1, probes.get());
                Method snapshot = ensure.getDeclaringClass().getDeclaredMethod("supplementedSnapshot");
                snapshot.setAccessible(true);
                assertEquals(java.util.Collections.emptySet(), snapshot.invoke(null), "探针可见不等于实际补全");
            }
        }
    }

    private void writeProperty(Path path, String key, String value) throws Exception {
        Properties properties = new Properties();
        properties.setProperty(key, value);
        try (OutputStream output = Files.newOutputStream(path)) {
            properties.store(output, null);
        }
    }

    @Test
    @DisplayName("缓存损坏时修复，内容更新时使用新路径")
    void repairsTruncatedCacheAndSeparatesRevisions() throws Exception {
        byte[] bytes = {1, 2, 3};
        File first = ProviderModules.cache(cache, "BUKKIT", bytes);
        Files.write(first.toPath(), new byte[]{3, 2, 1});
        assertEquals(first, ProviderModules.cache(cache, "BUKKIT", bytes));
        assertArrayEquals(bytes, Files.readAllBytes(first.toPath()));
        assertNotEquals(first, ProviderModules.cache(cache, "BUKKIT", new byte[]{1, 2, 4}));
    }
}
