package taboolib.common.env;

import org.junit.jupiter.api.Test;

import java.net.URL;

import static org.junit.jupiter.api.Assertions.*;

class LocalDependencyUrlTest {

    @Test
    void 离线清单仅接受本地文件和本地压缩包() throws Exception {
        assertTrue(RuntimeEnvDependency.isLocal(new URL("file:/plugins/demo%20v1.json")));
        assertTrue(RuntimeEnvDependency.isLocal(new URL("jar:file:/plugins/demo.jar!/dependency.json")));
        assertFalse(RuntimeEnvDependency.isLocal(new URL("file://example.invalid/demo.json")));
        assertFalse(RuntimeEnvDependency.isLocal(new URL("jar:file://example.invalid/demo.jar!/dependency.json")));
        assertFalse(RuntimeEnvDependency.isLocal(new URL("file:////example.invalid/demo.json")));
        assertFalse(RuntimeEnvDependency.isLocal(new URL("file:/%5Cexample.invalid/demo.json")));
        assertFalse(RuntimeEnvDependency.isLocal(new URL("jar:https://example.invalid/demo.jar!/dependency.json")));
    }
}
