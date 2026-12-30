package taboolib.module.kether;

import org.junit.jupiter.api.Test;
import taboolib.common.OpenContainer;
import taboolib.common.OpenResult;
import taboolib.common.TabooLibContext;
import taboolib.common.platform.service.PlatformOpenContainer;
import taboolib.library.kether.DefaultRegistry;
import taboolib.library.kether.Quest;
import taboolib.library.kether.QuestAction;
import taboolib.library.kether.QuestActionParser;
import taboolib.library.kether.QuestContext;
import taboolib.library.kether.QuestReader;
import taboolib.module.kether.action.ActionProperty;

import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SharedKetherRegistrationsTest {

    private static final PlatformOpenContainer CONTAINERS = new PlatformOpenContainer() {
        @Override
        public String getLocalContainerName() {
            return "TabooLib";
        }

        @Override
        public List<OpenContainer> getOpenContainers() {
            return Collections.emptyList();
        }

        @Override
        public OpenContainer getOpenContainer(String name) {
            return null;
        }
    };

    private static final class Target {
    }

    @Test
    void independentRegistrationCannotReplaceOrRemoveLocalActions() throws Exception {
        String namespace = "remote-" + System.nanoTime();
        TabooLibContext plugin = context(namespace);
        TabooLibContext previous = TabooLibContext.bind(plugin);
        DefaultRegistry registry = (DefaultRegistry) Kether.INSTANCE.getScriptRegistry();
        QuestActionParser builtin = QuestActionParser.of(reader -> QuestAction.noop());
        registry.registerAction(namespace, "seq", builtin);
        try {
            SharedKetherRegistrations.Companion.remoteActions(Arrays.asList("seq", "external"), namespace, unused(OpenContainer.class));
            assertSame(builtin, registry.getExactParser(namespace, "seq"));
            assertTrue(registry.getExactParser(namespace, "external") instanceof RemoteActionParser);
            KetherLoader.Companion.registerParser(new ScriptActionParser<>(reader -> QuestAction.noop()),
                    new String[]{"external"}, namespace, true);
            QuestActionParser local = registry.getExactParser(namespace, "external");
            assertFalse(local instanceof RemoteActionParser);
            SharedKetherRegistrations.Companion.remoteActions(Collections.singletonList("*"), namespace, null);
            assertSame(builtin, registry.getExactParser(namespace, "seq"));
            assertSame(local, registry.getExactParser(namespace, "external"));
            close(plugin);
            assertFalse(registry.getParser("external", namespace).isPresent());
        } finally {
            TabooLibContext.unbind(previous);
            plugin.releaseResources();
            registry.removeExactParser(namespace, "seq");
            registry.removeExactParser(namespace, "external");
        }
    }

    @Test
    void sharedActionsRunAsOwnerAndInvalidateCachedCallsOnUnload() throws Exception {
        String key = "shared-" + System.nanoTime();
        TabooLibContext caller = context(key + "-caller");
        TabooLibContext plugin = context(key + "-owner");
        TabooLibContext previous = TabooLibContext.bind(caller);
        try {
            KetherShell.Cache cache = KetherShell.INSTANCE.getMainCache();
            TabooLibContext.bind(plugin);
            assertNotSame(cache, KetherShell.INSTANCE.getMainCache());
            ScriptActionParser<Object> parser = new ScriptActionParser<>(reader -> {
                assertSame(plugin, TabooLibContext.current());
                return new QuestAction<Object>() {
                    @Override
                    public CompletableFuture<Object> process(QuestContext.Frame frame) {
                        return CompletableFuture.completedFuture(TabooLibContext.current());
                    }
                };
            });
            KetherLoader.Companion.registerParser(parser, new String[]{key}, "kether", true);
            KetherLoader.Companion.registerProperty(new ScriptProperty<Target>(key) {
                @Override
                public OpenResult read(Target instance, String property) {
                    return OpenResult.successful(TabooLibContext.current());
                }

                @Override
                public OpenResult write(Target instance, String property, Object value) {
                    return OpenResult.failed();
                }
            }, Target.class, true);
            TabooLibContext.bind(caller);
            QuestAction<?> action = Kether.INSTANCE.getScriptRegistry().getParser(key).get().resolve(unused(QuestReader.class));
            assertSame(caller, TabooLibContext.current());
            QuestContext.Frame frame = unused(QuestContext.Frame.class);
            assertSame(plugin, action.process(frame).join());
            assertSame(plugin, ActionProperty.INSTANCE.getScriptProperty(new Target(), key));
            assertSame(caller, TabooLibContext.current());
            cache.getScriptMap().put(key, unused(Quest.class));
            close(plugin);
            assertFalse(cache.getScriptMap().containsKey(key));
            assertFalse(Kether.INSTANCE.getScriptRegistry().getParser(key).isPresent());
            assertThrows(IllegalStateException.class, () -> action.process(frame));
            assertSame(caller, TabooLibContext.current());
        } finally {
            TabooLibContext.unbind(previous);
            plugin.releaseResources();
            caller.releaseResources();
        }
    }

    @Test
    void asynchronousExecutorFollowsItsPluginLifetime() throws Exception {
        String key = "executor-" + System.nanoTime();
        TabooLibContext first = context(key + "-first");
        TabooLibContext second = context(key + "-second");
        TabooLibContext previous = TabooLibContext.bind(first);
        try {
            ScheduledExecutorService one = ScriptService.INSTANCE.getAsyncExecutor();
            TabooLibContext.bind(second);
            ScheduledExecutorService two = ScriptService.INSTANCE.getAsyncExecutor();
            assertNotSame(one, two);
            assertSame(first, one.submit(TabooLibContext::current).get(5, TimeUnit.SECONDS));
            first.releaseResources();
            assertTrue(one.isShutdown());
            assertSame(second, two.submit(TabooLibContext::current).get(5, TimeUnit.SECONDS));
        } finally {
            TabooLibContext.unbind(previous);
            first.releaseResources();
            second.releaseResources();
        }
    }

    /** 此动作不依赖脚本输入。若访问了占位参数，立即暴露测试前提的变化。 */
    private static <T> T unused(Class<T> type) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> {
            throw new AssertionError(method);
        }));
    }

    @Test
    void unloadingOverrideRestoresPreviousDefinition() throws Exception {
        String suffix = Long.toUnsignedString(System.nanoTime());
        TabooLibContext first = context("kether-override-first-" + suffix);
        TabooLibContext second = context("kether-override-second-" + suffix);
        ScriptProperty<Object> firstProperty = property("same-" + suffix);
        ScriptProperty<Object> secondProperty = property(firstProperty.getId());

        register(first, firstProperty);
        register(second, secondProperty);
        assertSame(secondProperty, Kether.INSTANCE.getRegisteredScriptProperty().get(Target.class).get(firstProperty.getId()));

        close(second);
        assertSame(firstProperty, Kether.INSTANCE.getRegisteredScriptProperty().get(Target.class).get(firstProperty.getId()));
        close(first);
        assertTrue(Kether.INSTANCE.getRegisteredScriptProperty().get(Target.class) == null
                || Kether.INSTANCE.getRegisteredScriptProperty().get(Target.class).isEmpty());
    }

    @Test
    void unloadingOneConsumerRemovesOnlyItsLocalProperty() throws Exception {
        String suffix = Long.toUnsignedString(System.nanoTime());
        TabooLibContext first = context("kether-first-" + suffix);
        TabooLibContext second = context("kether-second-" + suffix);
        ScriptProperty<Object> firstProperty = property("first-" + suffix);
        ScriptProperty<Object> secondProperty = property("second-" + suffix);

        register(first, firstProperty);
        register(second, secondProperty);

        Map<String, ScriptProperty<?>> values = Kether.INSTANCE.getRegisteredScriptProperty().get(Target.class);
        assertSame(firstProperty, values.get(firstProperty.getId()));
        assertSame(secondProperty, values.get(secondProperty.getId()));

        TabooLibContext previous = TabooLibContext.bind(first);
        try {
            SharedKetherRegistrations.Companion.current().close();
        } finally {
            TabooLibContext.unbind(previous);
        }

        values = Kether.INSTANCE.getRegisteredScriptProperty().get(Target.class);
        assertFalse(values.containsKey(firstProperty.getId()));
        assertSame(secondProperty, values.get(secondProperty.getId()));

        previous = TabooLibContext.bind(second);
        try {
            SharedKetherRegistrations.Companion.current().close();
        } finally {
            TabooLibContext.unbind(previous);
            first.releaseResources();
            second.releaseResources();
        }

        Map<Class<?>, ? extends Map<String, ScriptProperty<?>>> properties = Kether.INSTANCE.getRegisteredScriptProperty();
        assertTrue(properties.get(Target.class) == null || properties.get(Target.class).isEmpty());
    }

    private static TabooLibContext context(String name) {
        TabooLibContext context = TabooLibContext.of(name);
        context.serviceMap.put(PlatformOpenContainer.class.getName(), CONTAINERS);
        return context;
    }

    private static void close(TabooLibContext context) throws Exception {
        TabooLibContext previous = TabooLibContext.bind(context);
        try {
            SharedKetherRegistrations.Companion.current().close();
        } finally {
            TabooLibContext.unbind(previous);
            context.releaseResources();
        }
    }

    private static void register(TabooLibContext context, ScriptProperty<Object> property) {
        TabooLibContext previous = TabooLibContext.bind(context);
        try {
            KetherLoader.Companion.registerProperty(property, Target.class, true);
        } finally {
            TabooLibContext.unbind(previous);
        }
    }

    private static ScriptProperty<Object> property(String id) {
        return new ScriptProperty<Object>(id) {
            @Override
            public OpenResult read(Object instance, String key) {
                return OpenResult.successful();
            }

            @Override
            public OpenResult write(Object instance, String key, Object value) {
                return OpenResult.successful();
            }
        };
    }
}
