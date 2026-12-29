package taboolib.module.kether;

import org.junit.jupiter.api.Test;
import taboolib.common.OpenContainer;
import taboolib.common.OpenResult;
import taboolib.common.TabooLibContext;
import taboolib.common.platform.service.PlatformOpenContainer;

import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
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
