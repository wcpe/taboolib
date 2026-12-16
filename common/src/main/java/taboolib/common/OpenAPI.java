package taboolib.common;

import org.jetbrains.annotations.NotNull;

import java.util.Map;

/**
 * TabooLib
 * taboolib.common.OpenAPI
 *
 * @author sky
 * @since 2021/7/2 10:37 下午
 */
public class OpenAPI {

    @NotNull
    public static OpenResult call(String name, Object[] data) {
        // PrimitiveIO.debug("OpenAPI call {0}", name);
        // 是否有监听器明确表达了「已处理但失败/取消」（非 unhandled），这种 failed 必须向上透传
        boolean explicitlyFailed = false;
        for (Map.Entry<String, Object> entry : TabooLib.getAwakenedClasses().entrySet()) {
            if (entry.getValue() instanceof OpenListener) {
                OpenResult result = ((OpenListener) entry.getValue()).call(name, data);
                if (result.isSuccessful()) {
                    // PrimitiveIO.debug("  Handle by {0}", entry.getKey());
                    return result;
                }
                // 监听器明确表达了处理结果（如事件被取消）而不是「不认识这个方法」，
                // 这种 failed 是有意义的取消信号，必须向上透传。
                if (!result.isUnhandled()) {
                    explicitlyFailed = true;
                }
            }
        }
        // 没有任何监听器认领该调用：返回 unhandled，派发方据此放行而不是当取消吞包。
        return explicitlyFailed ? OpenResult.failed() : OpenResult.unhandled();
    }
}
