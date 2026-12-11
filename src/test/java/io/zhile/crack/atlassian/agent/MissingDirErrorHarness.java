package io.zhile.crack.atlassian.agent;

import java.lang.instrument.IllegalClassFormatException;

/**
 * 子 JVM 入口:验证 ATLASSIAN_DIR 指向不存在目录时,hook 2 抛出带明确信息的异常。
 * 由 KeyTransformerTest.missingAtlassianDirFailsWithExplicitMessage 以子 JVM 方式调用
 * (环境变量只能在子 JVM 里设置)。
 */
public final class MissingDirErrorHarness {

    public static void main(String[] args) {
        KeyTransformer transformer = new KeyTransformer();
        try {
            transformer.transform(null, "com/atlassian/extras/decoder/v2/Version2LicenseDecoder",
                    null, null, new byte[]{1});
            System.out.println("HARNESS: no exception");
        } catch (IllegalClassFormatException e) {
            System.out.println("HARNESS message: " + e.getMessage());
        } catch (Exception e) {
            System.out.println("HARNESS unexpected: " + e);
        }
    }
}
