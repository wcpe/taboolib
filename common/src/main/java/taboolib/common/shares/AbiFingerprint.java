package taboolib.common.shares;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

/**
 * 叶子库公开 ABI 指纹。
 * <p>
 * 对 jar 内公开/受保护类成员（类名、方法描述符、字段描述符）取哈希，用于判断两个版本的
 * 同一叶子库能否安全共享同一命名空间。指纹相同 → ABI 兼容 → 可在组内收敛到最高版本；
 * 指纹不同 → 必须各立命名空间，否则跨版本合并会抛出 {@link NoSuchMethodError}
 * （如 {@code ClassStructure.getFields()} 在 reflex 1.2.4 返回 {@code LinkedList}、
 * 在 1.2.5-wcpe.1 返回 {@code List}）。
 * <p>
 * 只采集公开/受保护成员：私有成员的增删不影响调用方链接；合成的 lambda 类与桥接方法
 * 被排除，避免编译器细节造成的误判（采集范围偏保守地宽，因为"把不兼容判成兼容"是
 * 灾难性错误方向，而"把兼容判成不兼容"只是少共享）。
 * <p>
 * 为避免对 ASM 的依赖（引导阶段 ASM 尚未加载、且运行时被重定位到其他命名空间），
 * 这里使用一个最小化的 class 文件解析器，只读取常量池、访问标志与成员表，
 * 跳过全部属性与字节码数据。
 * <p>
 * 线程安全，无内部状态。
 */
public final class AbiFingerprint {

    private static final int MAGIC = 0xCAFEBABE;
    private static final int CONSTANT_UTF8 = 1;
    private static final int CONSTANT_INTEGER = 3;
    private static final int CONSTANT_FLOAT = 4;
    private static final int CONSTANT_LONG = 5;
    private static final int CONSTANT_DOUBLE = 6;
    private static final int CONSTANT_CLASS = 7;
    private static final int CONSTANT_STRING = 8;
    private static final int CONSTANT_FIELDREF = 9;
    private static final int CONSTANT_METHODREF = 10;
    private static final int CONSTANT_INTERFACE_METHODREF = 11;
    private static final int CONSTANT_NAME_AND_TYPE = 12;
    private static final int CONSTANT_METHOD_HANDLE = 15;
    private static final int CONSTANT_METHOD_TYPE = 16;
    private static final int CONSTANT_DYNAMIC = 17;
    private static final int CONSTANT_INVOKE_DYNAMIC = 18;
    private static final int CONSTANT_MODULE = 19;
    private static final int CONSTANT_PACKAGE = 20;

    private static final int ACC_PUBLIC = 0x0001;
    private static final int ACC_PRIVATE = 0x0002;
    private static final int ACC_PROTECTED = 0x0004;
    private static final int ACC_BRIDGE = 0x0040;
    private static final int ACC_SYNTHETIC = 0x1000;

    private AbiFingerprint() {
    }

    /**
     * 计算一个 jar 文件的 ABI 指纹（十六进制 sha256）。
     *
     * @param jarFile       叶子库 jar
     * @param packagePrefix 只统计该包前缀下的类（如 {@code org/tabooproject/reflex}），
     *                      避免 jar 内打入的第三方依赖干扰；传 {@code null} 统计全部
     */
    @NotNull
    public static String of(@NotNull File jarFile, @Nullable String packagePrefix) throws IOException {
        List<String> lines = new ArrayList<>();
        try (JarFile jar = new JarFile(jarFile)) {
            List<JarEntry> classEntries = new ArrayList<>();
            Enumeration<JarEntry> it = jar.entries();
            while (it.hasMoreElements()) {
                JarEntry entry = it.nextElement();
                if (entry.getName().endsWith(".class")
                        && !entry.getName().equals("module-info.class")
                        && (packagePrefix == null || entry.getName().startsWith(packagePrefix))) {
                    classEntries.add(entry);
                }
            }
            // 条目按名字排序，保证与 jar 打包顺序无关的稳定结果
            classEntries.sort((a, b) -> a.getName().compareTo(b.getName()));
            for (JarEntry entry : classEntries) {
                try (InputStream in = jar.getInputStream(entry)) {
                    collectClass(in, lines);
                }
            }
        }
        // 全局排序一次，彻底消除遍历顺序差异
        Collections.sort(lines);
        return sha256(String.join("\n", lines));
    }

    /**
     * 解析一个 class 文件并把公开 ABI 行追加到 {@code out}。
     * 解析失败（损坏或新格式）时静默跳过，不让单个坏类中断整体指纹。
     */
    private static void collectClass(@NotNull InputStream in, @NotNull List<String> out) {
        byte[] bytes;
        try {
            bytes = readAllBytes(in);
        } catch (IOException ex) {
            return;
        }
        try {
            DataInputStream data = new DataInputStream(new ByteArrayInputStream(bytes));
            if (data.readInt() != MAGIC) {
                return;
            }
            data.readUnsignedShort(); // minor
            data.readUnsignedShort(); // major
            int cpCount = data.readUnsignedShort();
            String[] utf8 = new String[cpCount];
            int[] classNames = new int[cpCount];
            for (int i = 1; i < cpCount; i++) {
                int tag = data.readUnsignedByte();
                switch (tag) {
                    case CONSTANT_UTF8:
                        utf8[i] = data.readUTF();
                        break;
                    case CONSTANT_INTEGER:
                    case CONSTANT_FLOAT:
                        skip(data, 4);
                        break;
                    case CONSTANT_LONG:
                    case CONSTANT_DOUBLE:
                        skip(data, 8);
                        i++; // 占两个槽位
                        break;
                    case CONSTANT_CLASS:
                        classNames[i] = data.readUnsignedShort();
                        break;
                    case CONSTANT_STRING:
                    case CONSTANT_METHOD_TYPE:
                    case CONSTANT_MODULE:
                    case CONSTANT_PACKAGE:
                        skip(data, 2);
                        break;
                    case CONSTANT_FIELDREF:
                    case CONSTANT_METHODREF:
                    case CONSTANT_INTERFACE_METHODREF:
                    case CONSTANT_NAME_AND_TYPE:
                    case CONSTANT_DYNAMIC:
                    case CONSTANT_INVOKE_DYNAMIC:
                        skip(data, 4);
                        break;
                    case CONSTANT_METHOD_HANDLE:
                        skip(data, 3);
                        break;
                    default:
                        // 未知常量池标签：无法继续安全解析，放弃该类
                        return;
                }
            }
            int accessFlags = data.readUnsignedShort();
            int thisClassIndex = data.readUnsignedShort();
            int superClassIndex = data.readUnsignedShort();
            // 跳过接口表
            int interfaceCount = data.readUnsignedShort();
            skip(data, interfaceCount * 2);

            // 非公开类（包私有/私有内部类）不参与对外 ABI，但仍要跳过其成员表
            boolean exported = (accessFlags & (ACC_PUBLIC | ACC_PROTECTED)) != 0 && (accessFlags & ACC_SYNTHETIC) == 0;
            String header = "class " + resolveClassName(utf8, classNames, thisClassIndex)
                    + " extends " + resolveClassName(utf8, classNames, superClassIndex);
            if (exported) {
                out.add(header);
            }

            // 字段表
            int fieldCount = data.readUnsignedShort();
            for (int i = 0; i < fieldCount; i++) {
                int fieldAccess = data.readUnsignedShort();
                int nameIndex = data.readUnsignedShort();
                int descriptorIndex = data.readUnsignedShort();
                skipAttributes(data);
                if (!exported) continue;
                if ((fieldAccess & (ACC_PUBLIC | ACC_PROTECTED)) == 0) continue;
                if ((fieldAccess & ACC_SYNTHETIC) != 0) continue;
                out.add("field " + utf8At(utf8, nameIndex) + ":" + utf8At(utf8, descriptorIndex));
            }

            // 方法表
            int methodCount = data.readUnsignedShort();
            for (int i = 0; i < methodCount; i++) {
                int methodAccess = data.readUnsignedShort();
                int nameIndex = data.readUnsignedShort();
                int descriptorIndex = data.readUnsignedShort();
                skipAttributes(data);
                if (!exported) continue;
                if ((methodAccess & (ACC_PUBLIC | ACC_PROTECTED)) == 0) continue;
                if ((methodAccess & ACC_SYNTHETIC) != 0) continue;
                if ((methodAccess & ACC_BRIDGE) != 0) continue;
                out.add("method " + utf8At(utf8, nameIndex) + utf8At(utf8, descriptorIndex));
            }
            // 类属性表无需处理
        } catch (IOException ignored) {
            // 损坏的 class：跳过，不影响其余类
        }
    }

    /**
     * 由 CONSTANT_Class 项解析类名（其 name_index 指向 UTF8 项）。
     */
    @NotNull
    private static String resolveClassName(@NotNull String[] utf8, @NotNull int[] classNames, int classIndex) {
        if (classIndex <= 0 || classIndex >= classNames.length) {
            return "?";
        }
        int nameIndex = classNames[classIndex];
        if (nameIndex == 0 || nameIndex >= utf8.length) {
            return "?";
        }
        String value = utf8[nameIndex];
        return value == null ? "?" : value;
    }

    @NotNull
    private static String utf8At(@NotNull String[] utf8, int index) {
        if (index <= 0 || index >= utf8.length) {
            return "?";
        }
        String value = utf8[index];
        return value == null ? "?" : value;
    }

    private static void skip(@NotNull DataInputStream data, int count) throws IOException {
        int remaining = count;
        while (remaining > 0) {
            int skipped = data.skipBytes(remaining);
            if (skipped <= 0) {
                throw new IOException("unexpected EOF");
            }
            remaining -= skipped;
        }
    }

    private static void skipAttributes(@NotNull DataInputStream data) throws IOException {
        int count = data.readUnsignedShort();
        for (int i = 0; i < count; i++) {
            data.readUnsignedShort(); // name_index
            long length = data.readInt() & 0xFFFFFFFFL;
            long remaining = length;
            while (remaining > 0) {
                long skipped = data.skip(remaining);
                if (skipped <= 0) {
                    throw new IOException("unexpected EOF");
                }
                remaining -= skipped;
            }
        }
    }

    private static byte[] readAllBytes(@NotNull InputStream in) throws IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int read;
        while ((read = in.read(buffer)) != -1) {
            out.write(buffer, 0, read);
        }
        return out.toByteArray();
    }

    @NotNull
    private static String sha256(@NotNull String content) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(content.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException ex) {
            // JVM 必备算法，不可能缺
            throw new IllegalStateException(ex);
        }
    }
}
