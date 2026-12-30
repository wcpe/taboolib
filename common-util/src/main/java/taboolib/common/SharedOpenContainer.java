package taboolib.common;

import org.jetbrains.annotations.NotNull;

/** 共享提供者内的插件共用 OpenAPI，通过目标平台实例区分回调所用的上下文。 */
public final class SharedOpenContainer implements OpenContainer {

    private final String name;
    private final Object owner;

    public SharedOpenContainer(@NotNull String name, @NotNull Object owner) {
        this.name = name;
        this.owner = owner;
    }

    @Override
    public boolean isValid() {
        return TabooLibContext.findByOwner(owner) != null;
    }

    @NotNull
    @Override
    public String getName() {
        return name;
    }

    @NotNull
    @Override
    public OpenResult call(@NotNull String method, Object[] args) {
        TabooLibContext target = TabooLibContext.findByOwner(owner);
        if (target == null) {
            throw new IllegalStateException("共享插件的上下文已释放：" + name);
        }
        TabooLibContext previous = TabooLibContext.bind(target);
        try {
            return OpenAPI.call(method, args);
        } finally {
            TabooLibContext.unbind(previous);
        }
    }
}
