package taboolib.abi;

import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.reflect.AccessFlag;
import java.lang.reflect.AccessFlag.Location;
import java.util.*;
import java.util.stream.Collectors;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.objectweb.asm.Opcodes.*;
import static taboolib.abi.BinaryApiCheck.*;

/** 一个正式构件的一个加载范围。仅序列化检查器解析出的链接面，不重新扫描类。 */
record AbiSnapshot(String artifact, String platform, Map<String, Entry> types) {
    private static final String VERSION = "1";
    private static final String GROUP = "top.wcpe.taboolib";
    private static final int TYPE = ACC_PUBLIC | ACC_PROTECTED | ACC_STATIC | ACC_FINAL | ACC_ABSTRACT |
            ACC_INTERFACE | ACC_ANNOTATION | ACC_ENUM;
    private static final int MEMBER = ACC_PUBLIC | ACC_PROTECTED | ACC_STATIC | ACC_FINAL | ACC_SYNTHETIC;
    private static final int METHOD = MEMBER | ACC_ABSTRACT | ACC_BRIDGE | ACC_VARARGS;
    private static final int FIELD = MEMBER | ACC_ENUM | ACC_VOLATILE | ACC_TRANSIENT;

    record Entry(int flags, String parent, Set<String> interfaces, Surface surface) {
        Entry {
            flags &= TYPE;
            interfaces = Collections.unmodifiableSet(new TreeSet<>(interfaces));
            var members = new TreeMap<Signature, Member>();
            surface.members().forEach((key, m) -> members.put(key,
                    new Member(m.owner(), m.flags() & (key.method() ? METHOD : FIELD), m.fromInterface())));
            surface = new Surface(Collections.unmodifiableMap(members),
                    Collections.unmodifiableSet(new TreeSet<>(surface.parents())),
                    Set.copyOf(surface.unresolved()));
        }
    }

    AbiSnapshot {
        require(artifact.matches("[a-z0-9][a-z0-9-]*"), "构件标识无效");
        require(platform.equals("main") || platform.matches("[A-Z]+"), "平台标识无效");
        types = Collections.unmodifiableMap(new TreeMap<>(types));
    }

    private static String scope(String platform) {
        return platform.equals("main") ? "" : platform + "/";
    }

    static AbiSnapshot capture(String artifact, String platform, Hierarchy hierarchy) {
        String scope = scope(platform);
        var entries = new TreeMap<String, Entry>();
        hierarchy.declaredTypes.forEach((id, type) -> {
            if (prefix(id).equals(scope) && apiType(id, type.flags())) {
                entries.put(id.substring(scope.length()), new Entry(type.flags(), type.parent(),
                        type.interfaces(), hierarchy.surface(id)));
            }
        });
        return new AbiSnapshot(artifact, platform, entries);
    }

    private static String flags(int mask, Location location) {
        return AccessFlag.maskToAccessFlags(mask, location).stream()
                .map(AccessFlag::name).sorted().collect(Collectors.joining(","));
    }

    private static int flags(String text) {
        int mask = 0;
        for (String flag : text.split(",", -1)) {
            try {
                mask |= AccessFlag.valueOf(flag).mask();
            } catch (IllegalArgumentException invalid) {
                throw new IllegalArgumentException("未知访问标志");
            }
        }
        require(Integer.bitCount(mask & (ACC_PUBLIC | ACC_PROTECTED)) == 1, "可见性标志错误");
        return mask;
    }

    byte[] encode() {
        var out = new StringBuilder();
        row(out, "abi", VERSION, GROUP, artifact, platform);
        types.forEach((name, type) -> {
            String id = scope(platform) + name;
            row(out, "type", experimental(name) ? "experimental" : "stable", name,
                    flags(type.flags(), Location.INNER_CLASS), Objects.toString(type.parent(), ""));
            type.interfaces().forEach(it -> row(out, "interface", it));
            var surface = type.surface();
            surface.parents().forEach(base -> row(out, surface.unresolved().contains(base) ? "unresolved" : "base", base));
            surface.members().forEach((key, member) -> {
                String kind = key.method() ? "method" : "field";
                String access = flags(member.flags(), key.method() ? Location.METHOD : Location.FIELD);
                if (member.owner().equals(id)) {
                    row(out, kind, key.name(), key.descriptor(), access);
                } else {
                    row(out, kind, key.name(), key.descriptor(), access,
                            member.fromInterface() ? "interface" : "class", member.owner());
                }
            });
        });
        row(out, "end", Integer.toString(types.size()));
        return out.toString().getBytes(UTF_8);
    }

    private static void row(StringBuilder out, String... fields) {
        for (int i = 0; i < fields.length; i++) {
            if (i != 0) out.append('\t');
            String field = fields[i];
            for (int j = 0; j < field.length(); j++) {
                char c = field.charAt(j);
                if (c == '\\' || Character.isISOControl(c) || Character.isSurrogate(c) || Character.isWhitespace(c)) {
                    out.append("\\u").append(HexFormat.of().toHexDigits(c));
                } else {
                    out.append(c);
                }
            }
        }
        out.append('\n');
    }

    private static String unescape(String field) {
        if (!field.contains("\\")) return field;
        var out = new StringBuilder();
        for (int i = 0; i < field.length(); i++) {
            if (field.charAt(i) != '\\') {
                out.append(field.charAt(i));
            } else {
                require(field.startsWith("\\u", i) && i + 6 <= field.length(), "转义序列不完整");
                out.append((char) HexFormat.fromHexDigits(field, i + 2, i + 6));
                i += 5;
            }
        }
        return out.toString();
    }

    private static void require(boolean valid, String message) {
        if (!valid) throw new IllegalArgumentException("ABI 快照无效：" + message);
    }

    static AbiSnapshot decode(byte[] bytes) {
        var parser = new Parser(new String(bytes, UTF_8).split("\n", -1));
        AbiSnapshot result;
        try {
            result = parser.read();
        } catch (IllegalArgumentException error) {
            throw new IllegalArgumentException("ABI 快照第 " + (parser.line + 1) + " 行无效：" + error.getMessage(), error);
        }
        // 唯一的规范编码也排除了非法 UTF-8、非规范转义、错误的标志组合和乱序行。
        require(Arrays.equals(bytes, result.encode()), "内容与规范编码不一致");
        return result;
    }

    private static final class Parser {
        private final String[] lines;
        private int line;

        Parser(String[] lines) {
            this.lines = lines;
        }

        AbiSnapshot read() {
            require(lines.length >= 3 && lines[lines.length - 1].isEmpty(), "缺少终止换行");
            String[] header = lines[line].split("\t", -1);
            require(header.length == 5 && header[0].equals("abi") && header[2].equals(GROUP), "文件头错误");
            require(header[1].equals(VERSION), "未知格式版本");
            String scope = scope(header[4]);
            var entries = new TreeMap<String, Entry>();
            line++;
            while (line < lines.length - 2) {
                String[] type = lines[line].split("\t", -1);
                require(type.length == 5 && type[0].equals("type"), "缺少类型行");
                String name = unescape(type[2]);
                int access = flags(type[3]);
                require(prefix(name).isEmpty() && apiType(name, access), "类型不在当前分区的公开范围");
                require(!entries.containsKey(name), "类型重复");
                ClassDesc.ofInternalName(name);
                String parent = type[4].isEmpty() ? null : unescape(type[4]);
                if (parent != null) ClassDesc.ofInternalName(parent);
                entries.put(name, readEntry(scope + name, access, parent));
            }
            require(lines[line].equals("end\t" + entries.size()), "文件截断或类型数量不符");
            return new AbiSnapshot(header[3], header[4], entries);
        }

        private Entry readEntry(String id, int access, String parent) {
            var interfaces = new TreeSet<String>();
            var parents = new TreeSet<String>();
            var unresolved = new TreeSet<String>();
            var members = new TreeMap<Signature, Member>();
            line++;
            while (line < lines.length - 2 && !lines[line].startsWith("type\t")) {
                String[] row = lines[line].split("\t", -1);
                switch (row[0]) {
                    case "interface", "base", "unresolved" -> {
                        require(row.length == 2, "父类型行错误");
                        String base = unescape(row[1]);
                        ClassDesc.ofInternalName(base);
                        require((row[0].equals("interface") ? interfaces : parents).add(base), "父类型重复");
                        require(prefix(base).isEmpty() || prefix(base).equals(prefix(id)), "父类型跨平台");
                        if (row[0].equals("unresolved")) unresolved.add(base);
                    }
                    case "method", "field" -> {
                        require(row.length == 4 || row.length == 6, "成员行错误");
                        Signature key = signature(row);
                        boolean declared = row.length == 4;
                        String owner = declared ? id : unescape(row[5]);
                        boolean face = declared ? (access & ACC_INTERFACE) != 0 : row[4].equals("interface");
                        var member = new Member(owner, flags(row[3]), face);
                        if (key.method() && key.name().equals("<init>")) {
                            require(!face && (member.flags() & (ACC_STATIC | ACC_ABSTRACT)) == 0, "构造器标志错误");
                        }
                        if (!declared) {
                            require(parents.contains(owner) && !unresolved.contains(owner), "成员来源不属于已解析父链");
                            require(member.inheritedByChild(key), "该成员不可继承");
                        }
                        require(members.putIfAbsent(key, member) == null, "成员重复");
                    }
                    default -> throw new IllegalArgumentException("未知记录");
                }
                line++;
            }
            // 只核对文件内能确定的关系，不尝试用本机类路径补齐历史父类型。
            var direct = new TreeSet<>(interfaces);
            if (parent != null && !parent.equals("java/lang/Object")) direct.add(parent);
            require(!parents.contains(id) && direct.isEmpty() == parents.isEmpty(), "父链与类型声明不符");
            for (String base : direct) {
                require(parents.contains(base) || parents.contains(prefix(id) + base), "缺少直接父类型");
            }
            return new Entry(access, parent, interfaces, new Surface(members, parents, unresolved));
        }

        private Signature signature(String[] row) {
            var key = new Signature(unescape(row[1]), unescape(row[2]));
            require(!key.name().isEmpty() && !key.descriptor().isEmpty(), "缺少成员名称或描述符");
            require(key.name().chars().noneMatch(c -> ".;[/".indexOf(c) >= 0), "成员名称无效");
            if (key.method()) {
                var desc = MethodTypeDesc.ofDescriptor(key.descriptor());
                if (key.name().equals("<init>")) {
                    require(desc.returnType().descriptorString().equals("V"), "构造器返回类型无效");
                } else {
                    require(!key.name().contains("<") && !key.name().contains(">"), "方法名称无效");
                }
            } else {
                require(!key.descriptor().equals("V"), "字段类型错误");
                ClassDesc.ofDescriptor(key.descriptor());
            }
            return key;
        }
    }
}
