package taboolib.common.env;

import me.lucko.jarrelocator.JarRelocator;
import me.lucko.jarrelocator.Relocation;
import taboolib.common.PrimitiveIO;
import taboolib.common.RelocationOutput;
import taboolib.common.RuntimeCache;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/** Aether 和旧版下载器共用的重定位过程，不能在 Maven 或 Gradle 的原文件旁写入缓存。 */
public final class DependencyRelocator {

    private DependencyRelocator() {
    }

    public static File relocate(File source, Collection<JarRelocation> rules) throws IOException {
        String name = source.getName().substring(0, source.getName().lastIndexOf('.'));
        List<Relocation> relocations = new ArrayList<>();
        for (JarRelocation rule : rules) {
            relocations.add(rule.toRelocation());
        }
        if (RuntimeCache.isShared()) {
            // 同一坐标可以被本地重新发布，规则的顺序也会影响输出。
            StringBuilder key = new StringBuilder();
            for (JarRelocation rule : rules) {
                key.append('\0').append(rule.getPattern()).append('\0').append(rule.getRelocatedPattern());
            }
            return RuntimeCache.relocate(name + "-dependency-", () -> PrimitiveIO.getHash(PrimitiveIO.getHash(source) + key),
                    false, out -> new JarRelocator(source, out, relocations).run());
        }
        File jar = new File(source.getParentFile(), name + "_r2_" + Math.abs(rules.hashCode()) + ".jar");
        if (!jar.exists() || jar.length() == 0) {
            try (RelocationOutput output = new RelocationOutput(jar)) {
                new JarRelocator(source, output.file(), relocations).run();
                output.commit();
            }
        }
        return jar;
    }
}
