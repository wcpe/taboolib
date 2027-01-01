package taboolib.common.env.legacy;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.xml.sax.SAXException;
import taboolib.common.DependencySource;
import taboolib.common.PrimitiveIO;
import taboolib.common.PrimitiveSettings;
import taboolib.common.RelocationOutput;
import taboolib.common.RuntimeCache;
import taboolib.common.env.DependencyStatistics;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.file.Files;
import java.text.ParseException;
import java.util.Objects;

/**
 * Represents a maven repository that artifacts can be downloaded from
 *
 * @author Zach Deibert, sky
 * @since 1.0.0
 */
public class Repository extends AbstractXmlParser {

    /**
     * 仓库地址
     */
    private final String url;

    public Repository(String url) {
        this.url = url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }

    public Repository(Element node) throws ParseException {
        this(find("url", node, null));
    }

    public Repository() {
        this(PrimitiveSettings.REPO_CENTRAL);
    }

    /**
     * 从仓库下载依赖文件，以及它的 sha1 文件
     */
    public void downloadFile(Dependency dep, File out) throws IOException {
        // 获取文件扩展名
        String ext = out.getName().substring(out.getName().lastIndexOf('.') + 1);
        File checksum = new File(out.getPath() + ".sha1");
        downloadFile(dep, ext, out, checksum);
        // 实例模式不强制校验，无法确认完整性时仅跳过统计，保持原有加载行为。
        if ("jar".equals(ext)) {
            try {
                if (PrimitiveIO.validation(out, checksum)) {
                    DependencyStatistics.remote(url, dep.path(ext));
                }
            } catch (IllegalStateException | SecurityException ignored) {
                // 统计不能阻止旧版依赖注入。
            }
        }
    }

    File cacheDirectory() {
        return new File(RuntimeCache.repository(url), "legacy");
    }

    /** 每个文件独立加锁，解析传递依赖前释放锁。校验失败时不替换现有文件。 */
    File resolve(Dependency dep, String ext) throws IOException {
        File target = RuntimeCache.resolve(cacheDirectory(), dep.path(ext));
        File checksum = new File(target.getPath() + ".sha1");
        Files.createDirectories(target.getParentFile().toPath());
        return RuntimeCache.withLock(target, () -> {
            if (!PrimitiveIO.validation(target, checksum)) {
                try (RelocationOutput data = new RelocationOutput(target);
                     RelocationOutput hash = new RelocationOutput(checksum)) {
                    downloadFile(dep, ext, data.file(), hash.file());
                    if (!PrimitiveIO.validation(data.file(), hash.file())) {
                        throw new IOException("依赖文件校验失败 " + dep);
                    }
                    data.commit();
                    hash.commit();
                    DependencyStatistics.remote(url, dep.path(ext));
                }
            }
            return target;
        });
    }

    private void downloadFile(Dependency dep, String ext, File out, File checksum) throws IOException {
        if (DependencySource.offline()) throw DependencySource.missing(dep + ":" + ext);
        // 不打印仓库地址，避免将凭据及本地目录暴露到控制台。
        PrimitiveIO.println("正在下载依赖 {0}（{1}）", dep, ext);
        try {
            PrimitiveIO.downloadFile(dep.getURL(this, ext), out);
            PrimitiveIO.downloadFile(dep.getURL(this, ext + ".sha1"), checksum);
        } catch (IOException ex) {
            throw PrimitiveIO.sanitizedFailure("无法下载依赖 " + dep, ex);
        }
    }

    /**
     * 如果在 pom 中没有指定依赖项的最新版本，则设置依赖项的最新版本
     */
    public void getLatestVersion(Dependency dep) throws IOException {
        if (DependencySource.offline()) throw DependencySource.missing(dep.toString());
        try (InputStream ins = new URL(String.format("%s/%s/%s/maven-metadata.xml", getUrl(), dep.getGroupId().replace('.', '/'), dep.getArtifactId())).openStream()) {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            DocumentBuilder builder = factory.newDocumentBuilder();
            Document doc = builder.parse(ins);
            String release = find("release", doc.getDocumentElement(), "");
            dep.setVersion(release.isEmpty() ? find("version", doc.getDocumentElement()) : release);
        } catch (IOException | ParserConfigurationException | SAXException | ParseException ex) {
            throw PrimitiveIO.sanitizedFailure("无法读取依赖版本 " + dep, ex);
        }
    }

    public String getUrl() {
        return url;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof Repository)) return false;
        Repository that = (Repository) o;
        return Objects.equals(getUrl(), that.getUrl());
    }

    @Override
    public int hashCode() {
        return Objects.hash(getUrl());
    }

    @Override
    public String toString() {
        return "Repository";
    }
}
