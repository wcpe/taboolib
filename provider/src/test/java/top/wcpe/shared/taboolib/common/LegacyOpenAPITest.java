package top.wcpe.shared.taboolib.common;

import org.junit.jupiter.api.Test;
import taboolib.common.OpenListener;
import taboolib.common.OpenResult;
import taboolib.common.TabooLib;
import taboolib.common.TabooLibContext;

import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.*;

/** 模拟 6.3 容器按 Bukkit 入口推导包名，再反射调用 OpenAPI 的过程。 */
class LegacyOpenAPITest {

    @Test
    void nestedCallbackDoesNotInheritConsumer() {
        TabooLibContext provider = TabooLibContext.of("TabooLib");
        TabooLibContext consumer = TabooLibContext.of("test-consumer");
        ClassLoader previousLoader = provider.getPluginClassLoader();
        provider.setPluginClassLoader(OpenAPI.class.getClassLoader());
        TabooLibContext previous = TabooLibContext.bind(consumer);
        try {
            provider.awakenedClasses.put("test.provider", (OpenListener) (name, data) -> {
                if ("throw".equals(name)) throw new IllegalStateException("模拟异常");
                return OpenResult.successful(TabooLibContext.current());
            });
            consumer.awakenedClasses.put("test.consumer", (OpenListener) (name, data) -> {
                throw new AssertionError("回调误入消费插件");
            });
            assertSame(provider, OpenAPI.call("owner", new Object[0]).getValue());
            assertSame(consumer, TabooLibContext.getBound());
            assertThrows(IllegalStateException.class, () -> OpenAPI.call("throw", new Object[0]));
            assertSame(consumer, TabooLibContext.getBound());
        } finally {
            provider.awakenedClasses.remove("test.provider");
            consumer.awakenedClasses.remove("test.consumer");
            provider.setPluginClassLoader(previousLoader);
            TabooLibContext.unbind(previous);
        }
    }

    @Test
    void discoverAndDispatch() throws Exception {
        String main = "top.wcpe.shared.taboolib.platform.BukkitPlugin";
        assertNotNull(getClass().getResource("/" + main.replace('.', '/') + ".class"));
        String group = main.substring(0, main.indexOf("taboolib") - 1);
        Class<?> api = Class.forName(group + ".taboolib.common.OpenAPI");
        Method call = api.getMethod("call", String.class, Object[].class);
        TabooLibContext previous = TabooLibContext.bind(TabooLibContext.of("TabooLib"));
        try {
            OpenListener listener = (name, data) -> {
                if ("add".equals(name)) return OpenResult.successful(data[0]);
                if ("cancel".equals(name)) return OpenResult.failed();
                return OpenResult.unhandled();
            };
            TabooLib.getAwakenedClasses().put("test.legacy", listener);
            OpenResult handled = (OpenResult) call.invoke(null, "add", new Object[]{"seq"});
            assertTrue(handled.isSuccessful());
            assertEquals("seq", handled.getValue());
            OpenResult cancelled = (OpenResult) call.invoke(null, "cancel", new Object[0]);
            assertFalse(cancelled.isSuccessful());
            assertFalse(cancelled.isUnhandled());
            assertTrue(((OpenResult) call.invoke(null, "other", new Object[0])).isUnhandled());
        } finally {
            TabooLib.getAwakenedClasses().remove("test.legacy");
            TabooLibContext.unbind(previous);
        }
    }
}
