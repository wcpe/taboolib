package taboolib.common;

import sun.misc.Unsafe;
import taboolib.common.classloader.IsolatedClassLoader;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.security.SecureClassLoader;
import java.util.ArrayList;
import java.util.List;

import static taboolib.common.PrimitiveIO.t;

/**
 * @author sky
 * @since 2020-04-12 22:39
 */
public class ClassAppender {

    static MethodHandles.Lookup lookup;
    static Unsafe unsafe;
    static List<Callback> callbacks = new ArrayList<>();

    /**
     * 叶子库的目标类加载器（共享空间）。
     * <p>
     * 非 null 时，{@link #addPath(Path, boolean, boolean)} 在隔离模式下不再注入
     * {@link IsolatedClassLoader}，而是注入该共享加载器——用于把没有插件状态的叶子库
     * （kotlin/协程等）放进进程级共享空间，避免每个插件一份。
     * <p>
     * 由 RuntimeEnv 在加载 Kotlin 期间设置并在加载后恢复。设置/恢复发生在单个插件的
     * 加载调用栈内（服务端插件加载串行），用 volatile 保证可见性即可。
     */
    private static volatile ClassLoader leafLibraryTarget;

    static {
        try {
            Field field = Unsafe.class.getDeclaredField("theUnsafe");
            field.setAccessible(true);
            unsafe = (Unsafe) field.get(null);
            Field lookupField = MethodHandles.Lookup.class.getDeclaredField("IMPL_LOOKUP");
            Object lookupBase = unsafe.staticFieldBase(lookupField);
            long lookupOffset = unsafe.staticFieldOffset(lookupField);
            lookup = (MethodHandles.Lookup) unsafe.getObject(lookupBase, lookupOffset);
            // 如果第二个 IMPL_LOOKUP 没有找到，提示无法加载
            if (lookup == null) {
                PrimitiveIO.warning(t(
                        "未能找到 Unsafe lookup，TabooLib 将无法正常工作。",
                        "Unsafe lookup not found, TabooLib will not work properly."
                ));
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 从引导包读取共享加载器自己的字节。它只能依赖 JDK，由独立的空加载器定义，
     * 否则即使把所有插件参与者改成弱引用，加载器自身的 Class 也会保留首个插件。
     */
    public static URLClassLoader createSharedLoader(ClassLoader parent, String participants, ThreadLocal<Boolean> resolving) {
        String name = ClassAppender.class.getPackage().getName() + ".classloader.SharedLibrarySpace$SharedLoader";
        try (InputStream in = ClassAppender.class.getResourceAsStream("/" + name.replace('.', '/') + ".class")) {
            if (in == null) {
                throw new IllegalStateException("缺少共享加载器定义：" + name);
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int size;
            while ((size = in.read(buffer)) != -1) {
                out.write(buffer, 0, size);
            }
            byte[] bytes = out.toByteArray();
            ClassLoader host = (ClassLoader) lookup.findConstructor(SecureClassLoader.class,
                    MethodType.methodType(void.class, ClassLoader.class)).invoke((ClassLoader) null);
            Class<?> type = (Class<?>) lookup.findVirtual(ClassLoader.class, "defineClass",
                    MethodType.methodType(Class.class, String.class, byte[].class, int.class, int.class))
                    .invoke(host, name, bytes, 0, bytes.length);
            return (URLClassLoader) lookup.findStatic(type, "create", MethodType.methodType(
                    URLClassLoader.class, ClassLoader.class, String.class, ThreadLocal.class))
                    .invoke(parent, participants, resolving);
        } catch (Throwable ex) {
            throw new IllegalStateException("无法创建独立的叶子库共享加载器", ex);
        }
    }

    /**
     * 将文件添加到类路径中
     *
     * @param path       路径
     * @param isIsolated 是否沙箱化
     * @param isExternal 是否使用外部类加载器
     */
    public static ClassLoader addPath(Path path, boolean isIsolated, boolean isExternal) throws Throwable {
        File file = new File(path.toUri().getPath());
        // IsolatedClassLoader（或叶子库共享目标——共享空间优先于沙箱）
        if (isIsolated) {
            ClassLoader leafTarget = leafLibraryTarget;
            if (leafTarget != null) {
                addURL(leafTarget, ucp(leafTarget.getClass()), file, true);
                return leafTarget;
            }
            IsolatedClassLoader loader = IsolatedClassLoader.INSTANCE;
            loader.addURL(file.toURI().toURL());
            for (Callback i : callbacks) {
                i.add(loader, file, isExternal);
            }
            return loader;
        }
        ClassLoader loader = TabooLib.class.getClassLoader();
        // Application
        if (loader.getClass().getSimpleName().equals("AppClassLoader")) {
            addURL(loader, ucp(loader.getClass()), file, isExternal);
        }
        // Hybrid
        else if (loader.getClass().getName().equals("net.minecraft.launchwrapper.LaunchClassLoader")) {
            MethodHandle methodHandle = lookup.findVirtual(URLClassLoader.class, "addURL", MethodType.methodType(void.class, java.net.URL.class));
            methodHandle.invoke(loader, file.toURI().toURL());
        }
        // Bukkit
        else {
            addURL(loader, ucp(loader), file, isExternal);
        }
        return loader;
    }

    /**
     * 设置叶子库目标类加载器（共享空间），null 恢复默认。
     * @return 之前的值（供调用方恢复）
     */
    public static ClassLoader setLeafLibraryTarget(ClassLoader target) {
        ClassLoader previous = leafLibraryTarget;
        leafLibraryTarget = target;
        return previous;
    }

    /**
     * 加载一个文件到指定 ClassLoader
     * <p>
     * 用于共享库空间：把叶子库注入进程级共享加载器，所有插件共用同一份类。
     * （URLClassLoader.addURL 为 protected，统一走 Unsafe 反射注入路径）
     *
     * @param path   路径
     * @param loader 目标类加载器
     */
    public static void addPath(Path path, ClassLoader loader) throws Throwable {
        File file = new File(path.toUri().getPath());
        addURL(loader, ucp(loader.getClass()), file, true);
    }

    /**
     * 获取 addPath 函数所使用的 ClassLoader（原函数为：judgeAddPathClassLoader）
     */
    public static ClassLoader getClassLoader() {
        return PrimitiveSettings.IS_ISOLATED_MODE ? IsolatedClassLoader.INSTANCE : TabooLib.class.getClassLoader();
    }

    /**
     * 判断类是否粗在
     */
    public static boolean isExists(String path) {
        try {
            Class.forName(path, false, getClassLoader());
            return true;
        } catch (ClassNotFoundException ignored) {
            return false;
        }
    }

    private static void addURL(ClassLoader loader, Field ucpField, File file, boolean isExternal) throws Throwable {
        if (ucpField == null) {
            throw new IllegalStateException("ucp field not found");
        }
        if (lookup == null) {
            throw new IllegalStateException("lookup not found");
        }
        Object ucp = unsafe.getObject(loader, unsafe.objectFieldOffset(ucpField));
        try {
            MethodHandle methodHandle = lookup.findVirtual(ucp.getClass(), "addURL", MethodType.methodType(void.class, URL.class));
            methodHandle.invoke(ucp, file.toURI().toURL());
            for (Callback i : callbacks) {
                i.add(loader, file, isExternal);
            }
        } catch (NoSuchMethodError e) {
            throw new IllegalStateException("Unsupported (classloader: " + loader.getClass().getName() + ", ucp: " + ucp.getClass().getName() + ")", e);
        }
    }

    private static Field ucp(ClassLoader loader) {
        try {
            return URLClassLoader.class.getDeclaredField("ucp");
        } catch (NoSuchFieldError | NoSuchFieldException ignored) {
            return ucp(loader.getClass());
        }
    }

    private static Field ucp(Class<?> loader) {
        try {
            return loader.getDeclaredField("ucp");
        } catch (NoSuchFieldError | NoSuchFieldException e2) {
            Class<?> superclass = loader.getSuperclass();
            if (superclass == Object.class) {
                return null;
            }
            return ucp(superclass);
        }
    }

    public static void registerCallback(Callback callback) {
        callbacks.add(callback);
    }

    public interface Callback {

        void add(ClassLoader loader, File file, boolean isExternal);
    }
}
