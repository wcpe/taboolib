package top.wcpe.shared.taboolib.common;

import taboolib.common.OpenResult;
import taboolib.common.TabooLibContext;

/** 旧版容器按入口包名反射调用此方法，监听器和 Kether 注册表仍由共享框架管理。 */
public final class OpenAPI {

    private OpenAPI() {
    }

    public static OpenResult call(String name, Object[] data) {
        // 消费者在生命周期线程内调用旧版插件时，旧版可能同步回调提供者。
        // 暂时移除调用方绑定，让当前入口的类加载器确定归属，避免把消息交给其他消费者。
        TabooLibContext previous = TabooLibContext.getBound();
        TabooLibContext.unbind(null);
        try {
            return taboolib.common.OpenAPI.call(name, data);
        } finally {
            TabooLibContext.unbind(previous);
        }
    }
}
