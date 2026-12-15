package taboolib.common;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Field;

public class OpenResult {

    private final boolean successful;
    private final Object value;
    /**
     * 是否「无人认领」：没有任何监听器处理该调用（而不是监听器显式取消）。
     *
     * 派发方（ProtocolHandler.handlePacket）据此区分两种 failed：
     * 「某插件显式取消了这个包」必须吞包；「该插件没有认领这个方法的监听器」
     * 只是它没参与，绝不能按取消论处吞掉全服数据包。
     */
    private final boolean unhandled;

    public OpenResult(boolean successful, @Nullable Object value) {
        this(successful, value, false);
    }

    public OpenResult(boolean successful, @Nullable Object value, boolean unhandled) {
        this.successful = successful;
        this.value = value;
        this.unhandled = unhandled;
    }

    /**
     * 是否成功
     *
     * @return boolean 是否成功
     */
    public boolean isSuccessful() {
        return successful;
    }

    /**
     * 是否失败
     *
     * @return boolean 是否失败
     */
    public boolean isFailed() {
        return !successful;
    }

    /**
     * 是否「无人认领」——没有任何监听器处理该调用，而不是监听器显式取消。
     *
     * @return boolean 是否无人认领
     */
    public boolean isUnhandled() {
        return unhandled;
    }

    /**
     * 获取返回值
     *
     * @return Object 返回值
     */
    @Nullable
    public Object getValue() {
        return value;
    }

    /**
     * 创建一个成功的 OpenResult
     *
     * @return OpenResult
     */
    @NotNull
    public static OpenResult successful() {
        return new OpenResult(true, null);
    }

    /**
     * 创建一个带有返回值的成功的 OpenResult
     *
     * @param value 返回值
     * @return OpenResult
     */
    @NotNull
    public static OpenResult successful(@Nullable Object value) {
        return new OpenResult(true, value);
    }

    /**
     * 创建一个失败的 OpenResult
     *
     * @return OpenResult
     */
    @NotNull
    public static OpenResult failed() {
        return new OpenResult(false, null);
    }

    /**
     * 创建一个「无人认领」的 OpenResult：没有任何监听器处理该调用。
     *
     * 与 {@link #failed()} 的区别是语义而非取值——调用方必须把它当作「无事发生」放行，
     * 不能当作监听器主动取消了这次调用。
     *
     * @return OpenResult
     */
    @NotNull
    public static OpenResult unhandled() {
        return new OpenResult(false, null, true);
    }

    /**
     * 从其他插件的 OpenResult 转换为当前插件的 OpenResult
     */
    public static OpenResult cast(Object source) {
        if (source == null) {
            return failed();
        }
        if (source instanceof OpenResult) {
            return (OpenResult) source;
        }
        Object successful = readField(source, "successful");
        Object value = readField(source, "value");
        // 旧版本的 OpenResult 没有 unhandled 字段：缺字段按 false 处理，语义退回旧行为。
        Object unhandled = readFieldOrNull(source, "unhandled");
        return new OpenResult(Boolean.TRUE.equals(successful), value, Boolean.TRUE.equals(unhandled));
    }

    /**
     * 读取可选字段：字段不存在时返回 null 而不是抛异常（用于跨版本兼容）。
     */
    private static Object readFieldOrNull(Object source, String fieldName) {
        Class<?> type = source.getClass();
        while (type != null) {
            try {
                Field field = type.getDeclaredField(fieldName);
                field.setAccessible(true);
                return field.get(source);
            } catch (NoSuchFieldException ignored) {
                type = type.getSuperclass();
            } catch (IllegalAccessException ex) {
                return null;
            }
        }
        return null;
    }

    private static Object readField(Object source, String fieldName) {
        Class<?> type = source.getClass();
        while (type != null) {
            try {
                Field field = type.getDeclaredField(fieldName);
                field.setAccessible(true);
                return field.get(source);
            } catch (NoSuchFieldException ignored) {
                type = type.getSuperclass();
            } catch (IllegalAccessException ex) {
                throw new IllegalStateException("Cannot access field '" + fieldName + "' in " + source.getClass().getName(), ex);
            }
        }
        throw new IllegalArgumentException("Field '" + fieldName + "' not found in " + source.getClass().getName());
    }
}
