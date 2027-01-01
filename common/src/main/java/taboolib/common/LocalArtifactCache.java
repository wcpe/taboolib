package taboolib.common;

import javax.xml.stream.FactoryConfigurationError;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Locale;
import java.util.jar.JarFile;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 只读探测构建工具已下载的构件，不在外部仓库创建校验文件或重定位副本。 */
public final class LocalArtifactCache {

    private static final Pattern GRADLE_HASH = Pattern.compile("[a-fA-F0-9]{1,40}");

    private LocalArtifactCache() {
    }

    private static final class Roots {
        private static final File HOME = new File(System.getProperty("user.home", "."));
        private static final File MAVEN = mavenRepository(HOME, System.getProperty("maven.repo.local"),
                first(System.getenv("MAVEN_REPO_LOCAL"), System.getenv("MAVEN_LOCAL_REPOSITORY"), System.getenv("M2_REPO"),
                        option("MAVEN_ARGS", "maven.repo.local"), option("MAVEN_OPTS", "maven.repo.local")),
                first(System.getenv("MAVEN_USER_HOME"), System.getenv("MAVEN_CONFIG")),
                first(System.getenv("MAVEN_HOME"), System.getenv("M2_HOME")));
        private static final File GRADLE = gradleCache(HOME, System.getProperty("gradle.user.home"),
                first(System.getenv("GRADLE_USER_HOME"), option("GRADLE_OPTS", "gradle.user.home")));
        private static final String READ_ONLY = first(System.getenv("GRADLE_RO_DEP_CACHE"));
        private static final File GRADLE_READ_ONLY = READ_ONLY == null ? null : new File(READ_ONLY, "modules-2/files-2.1");
    }

    /** 传入 Maven 仓库相对路径。返回原文件，未命中或不能确定具体版本时返回空。 */
    public static File find(String path) {
        if (DependencySource.CURRENT != DependencySource.DEFAULT) {
            return find(path, new File("libraries"));
        }
        File found = find(path, Roots.MAVEN, Roots.GRADLE, Roots.GRADLE_READ_ONLY);
        // 已预热的旧服、离线安装包仍可就地使用原有依赖，绝不将其推送给其他实例。
        if (found == null) return find(path, new File("libraries"));
        CacheStatistics.candidate(found, found.equals(new File(Roots.MAVEN, path)));
        return found;
    }

    /** 跨仓库、跨版本去重，同一个模块的不同分类器和扩展名仍可分别加载。 */
    public static String moduleId(File file) {
        if (DependencySource.CURRENT != DependencySource.DEFAULT) {
            return mavenModuleId(new File("libraries"), file);
        }
        String id = moduleId(file, Roots.MAVEN, Roots.GRADLE, Roots.GRADLE_READ_ONLY);
        return id != null ? id : mavenModuleId(new File("libraries"), file);
    }

    static String moduleId(File file, File maven, File... caches) {
        Path path = file.toPath().toAbsolutePath().normalize();
        for (File cache : caches) {
            if (cache == null) continue;
            Path modules = cache.toPath().toAbsolutePath().normalize();
            if (path.startsWith(modules)) {
                Path relative = modules.relativize(path);
                if (relative.getNameCount() == 5) {
                    return moduleId(relative.getName(0).toString(), relative.getName(1).toString(),
                            relative.getName(2).toString(), file.getName());
                }
            }
        }
        return mavenModuleId(maven, file);
    }

    private static String moduleId(String group, String artifact, String version, String name) {
        String id = group + ":" + artifact;
        String prefix = artifact + "-" + version;
        int dot = name.lastIndexOf('.');
        if (!name.startsWith(prefix) || dot < prefix.length()) return id;
        String extension = name.substring(dot + 1);
        String classifier = name.startsWith(prefix + "-") && dot > prefix.length()
                ? name.substring(prefix.length() + 1, dot) : "";
        return extension.equals("jar") && classifier.isEmpty() ? id : id + ":" + extension + ":" + classifier;
    }

    /** 自管的解析器仓库也沿用 Maven 的目录布局。 */
    public static String mavenModuleId(File mavenRoot, File file) {
        Path path = file.toPath().toAbsolutePath().normalize();
        Path repository = mavenRoot.toPath().toAbsolutePath().normalize();
        if (!path.startsWith(repository)) return null;
        Path relative = repository.relativize(path);
        int artifact = relative.getNameCount() - 3;
        if (artifact <= 0) return null;
        String group = relative.subpath(0, artifact).toString().replace(File.separatorChar, '.');
        return moduleId(group, relative.getName(artifact).toString(), relative.getName(artifact + 1).toString(), file.getName());
    }

    /** 离线读取指定的自管仓库或实例目录，复用固定版本、摘要及文件结构校验。 */
    public static File findIn(File directory, String path) {
        return find(path, directory);
    }

    static File find(String path, File maven, File... caches) {
        String[] parts = path.replace(File.separatorChar, '/').split("/", -1);
        int n = parts.length;
        if (n < 4) return null;
        for (String part : parts) {
            if (part.isEmpty() || part.equals(".") || part.equals("..") || part.indexOf(':') >= 0 || part.indexOf('\\') >= 0) {
                return null;
            }
        }
        String artifact = parts[n - 3];
        String version = parts[n - 2];
        String fileName = parts[n - 1];
        if (!isFixedVersion(version) || !(fileName.endsWith(".jar") || fileName.endsWith(".pom"))) return null;
        String base = fileName.substring(0, fileName.length() - 4);
        String expected = artifact + "-" + version;
        if (!base.equals(expected) && !base.startsWith(expected + "-")) return null;

        File local = new File(maven, path);
        if (valid(maven, local, null)) return local;
        // Gradle 目录以组名原文和内容摘要索引，只查看当前版本的摘要目录。
        String group = String.join(".", Arrays.copyOf(parts, n - 3));
        File found = null;
        for (File cache : caches) {
            if (cache == null) continue;
            File directory = new File(cache, group + "/" + artifact + "/" + version);
            File[] entries = directory.listFiles();
            if (entries == null) continue;
            for (File entry : entries) {
                String hash = entry.getName();
                if (!GRADLE_HASH.matcher(hash).matches()) continue;
                File candidate = new File(entry, fileName);
                if (!valid(cache, candidate, hash)) continue;
                // 可写和只读缓存可能都保存同一份文件。内容不同才需要交回原解析器。
                if (found != null && !found.getParentFile().getName().equalsIgnoreCase(hash)) return null;
                if (found == null) found = candidate;
            }
        }
        return found;
    }

    private static boolean isFixedVersion(String version) {
        String upper = version.toUpperCase(Locale.ROOT);
        return !upper.endsWith("SNAPSHOT") && !upper.equals("RELEASE") && !upper.equals("LATEST")
                && !upper.startsWith("LATEST.") && !version.endsWith("+") && !version.contains("*")
                && !version.startsWith("[") && !version.startsWith("(") && !version.contains("${");
    }

    private static boolean valid(File root, File file, String gradleHash) {
        try {
            if (!file.isFile() || file.length() == 0 || !file.getCanonicalFile().toPath().startsWith(root.getCanonicalFile().toPath())) {
                return false;
            }
            if (gradleHash != null) {
                // Gradle 将摘要按整数转成十六进制，可能省略前导零。
                if (!new BigInteger(PrimitiveIO.getHash(file), 16).equals(new BigInteger(gradleHash, 16))) return false;
            } else {
                // 本地安装的 Maven 构件可能没有旁路校验文件。
                File checksum = new File(file.getPath() + ".sha1");
                if (checksum.exists()) {
                    if (!checksum.isFile() || checksum.length() > 4096 || Files.isSymbolicLink(checksum.toPath())) return false;
                    String expected = new String(Files.readAllBytes(checksum.toPath()), StandardCharsets.US_ASCII).trim().split("\\s+", 2)[0];
                    if (!PrimitiveIO.getHash(file).equalsIgnoreCase(expected)) return false;
                }
            }
            if (file.getName().endsWith(".pom")) return readXml(file, "project") != null;
            try (JarFile jar = new JarFile(file)) {
                return jar.size() > 0;
            }
        } catch (IOException | IllegalStateException | SecurityException ignored) {
            // 外部缓存可能在探测期间被构建工具清理。
            return false;
        }
    }

    static File gradleCache(File home, String property, String environment) {
        String path = first(property, environment);
        File directory = path == null ? new File(home, ".gradle") : new File(path);
        return new File(directory, "caches/modules-2/files-2.1");
    }

    static File mavenRepository(File home, String property, String environment, String user, String installation) {
        String path = first(property, environment);
        if (path != null) return new File(path);
        File settings = user == null || user.startsWith("-") ? new File(home, ".m2") : new File(user);
        String configured = readXml(new File(settings, "settings.xml"), "settings");
        if (configured == null && installation != null) {
            configured = readXml(new File(installation, "conf/settings.xml"), "settings");
        }
        if (configured != null) {
            String expanded = expandSettingsPath(configured, home);
            if (expanded != null && new File(expanded).isAbsolute()) return new File(expanded);
        }
        return new File(settings, "repository");
    }

    /** 只解析目标系统属性，不执行命令，也不记录可能含凭据的完整选项。 */
    private static String option(String env, String key) {
        String options = System.getenv(env);
        if (options == null) return null;
        String prefix = "-D" + key + "=";
        String value = null;
        Matcher tokens = Pattern.compile("(?:[^\\s\"']++|\"[^\"]*\"|'[^']*')+").matcher(options);
        while (tokens.find()) {
            String token = tokens.group().replace("\"", "").replace("'", "");
            if (token.startsWith(prefix)) value = token.substring(prefix.length());
        }
        return value;
    }

    private static String expandSettingsPath(String configured, File home) {
        Matcher matcher = Pattern.compile("\\$\\{env\\.([a-zA-Z_][a-zA-Z0-9_]*)}").matcher(configured);
        StringBuffer result = new StringBuffer();
        while (matcher.find()) {
            String value = System.getenv(matcher.group(1));
            if (value == null) return null;
            matcher.appendReplacement(result, Matcher.quoteReplacement(value));
        }
        String path = matcher.appendTail(result).toString().replace("${user.home}", home.getPath());
        return path.contains("${") ? null : path;
    }

    private static String first(String... values) {
        for (String value : values) {
            if (value != null && !value.trim().isEmpty()) return value.trim();
        }
        return null;
    }

    /** 校验 POM 结构，或只提取 Maven 设置根节点下的 localRepository，禁止外部实体。 */
    private static String readXml(File file, String root) {
        if (!file.isFile()) return null;
        try (InputStream stream = Files.newInputStream(file.toPath())) {
            XMLInputFactory factory = XMLInputFactory.newFactory();
            factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
            factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
            XMLStreamReader xml = factory.createXMLStreamReader(stream);
            try {
                if (xml.nextTag() != XMLStreamReader.START_ELEMENT || !root.equals(xml.getLocalName())) return null;
                int depth = 1;
                while (xml.hasNext()) {
                    int event = xml.next();
                    if (event == XMLStreamReader.START_ELEMENT) {
                        if (++depth == 2 && "settings".equals(root) && "localRepository".equals(xml.getLocalName())) {
                            return xml.getElementText().trim();
                        }
                    } else if (event == XMLStreamReader.END_ELEMENT) {
                        depth--;
                    }
                }
                return "project".equals(root) ? root : null;
            } finally {
                xml.close();
            }
        } catch (IOException | XMLStreamException | IllegalArgumentException | FactoryConfigurationError ignored) {
            return null;
        }
    }
}
