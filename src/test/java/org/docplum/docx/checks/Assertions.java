package org.docplum.docx.checks;

import java.io.IOException;

/** 输入拒绝必须走 IOException 并带有诊断，其他异常原样抛出。 */
public final class Assertions {
    private Assertions() {}

    public interface Operation { void run() throws IOException; }

    public static void rejects(Operation operation) {
        try {
            operation.run();
            throw new AssertionError("应拒绝无效输入或不安全的覆盖");
        } catch (IOException expected) {
            require(!expected.getMessage().isEmpty(), "失败时应提供诊断");
        }
    }

    public static void require(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
}
