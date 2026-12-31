package taboolib.common;

import taboolib.common.platform.Platform;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** 只把当前宿主的补充模块加入提供者的类加载器，其他平台的类不会参加扫描。 */
final class ProviderModules {

    private ProviderModules() {
    }

    static void init() throws Throwable {
        load(Platform.CURRENT.name(), PrimitiveLoader.getCacheFile().toPath());
    }

    static void load(String platform, Path directory) throws Throwable {
        String modules = PrimitiveSettings.RUNTIME_PROPERTIES.getProperty("bundled-modules." + platform);
        if (modules == null || modules.trim().isEmpty()) {
            return;
        }
        String name = "META-INF/libraries/taboolib/" + platform + ".jar";
        try (InputStream source = ProviderModules.class.getClassLoader().getResourceAsStream(name)) {
            if (source == null) {
                throw new IOException("提供者缺少当前平台的内嵌模块：" + name);
            }
            File jar = cache(directory, platform, PrimitiveIO.readFully(source));
            PrimitiveLoader.loadBundledPlatform(jar, modules);
        }
    }

    /** 内容变化时使用新路径，避免升级后复用上次启动的模块。写完再替换，防止中断留下半份文件。 */
    static File cache(Path directory, String platform, byte[] bytes) throws IOException, NoSuchAlgorithmException {
        String hash = PrimitiveIO.bytesToHex(MessageDigest.getInstance("SHA-1").digest(bytes));
        Path target = directory.resolve("provider-" + platform + "-" + hash + ".jar");
        if (Files.isRegularFile(target) && hash.equals(PrimitiveIO.getHash(target.toFile()))) {
            return target.toFile();
        }
        return RuntimeCache.withLock(target.toFile(), () -> {
            if (!Files.isRegularFile(target) || !hash.equals(PrimitiveIO.getHash(target.toFile()))) {
                try (RelocationOutput output = new RelocationOutput(target.toFile())) {
                    Files.write(output.file().toPath(), bytes);
                    output.commit();
                }
            }
            return target.toFile();
        });
    }
}
