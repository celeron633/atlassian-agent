package io.zhile.crack.atlassian;

import io.zhile.crack.atlassian.agent.KeyTransformer;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/** 测试辅助:定位 agent fat jar、启动子 JVM 并读取输出。 */
public final class TestSupport {

    private TestSupport() {
    }

    /** 定位 agent fat jar:-Datlassian.agent.jar=<jar> 优先,否则由 code source 推导。 */
    public static File locateAgentJar() {
        String override = System.getProperty("atlassian.agent.jar");
        if (override != null) {
            File f = new File(override);
            return f.isFile() ? f : null;
        }
        try {
            File jar = new File(KeyTransformer.class.getProtectionDomain()
                    .getCodeSource().getLocation().toURI());
            return jar.isFile() ? jar : null;
        } catch (Exception e) {
            return null;
        }
    }

    public static File javaExecutable() {
        return new File(System.getProperty("java.home"),
                "bin" + File.separator + (File.separatorChar == '\\' ? "java.exe" : "java"));
    }

    /** 启动子 JVM,等待退出,返回退出码与合并后的 stdout+stderr 输出。 */
    public static Result run(ProcessBuilder pb) throws Exception {
        Process process = pb.redirectErrorStream(true).start();
        String output = readAll(process.getInputStream());
        int exitCode = process.waitFor();
        return new Result(exitCode, output);
    }

    public static final class Result {
        public final int exitCode;
        public final String output;

        Result(int exitCode, String output) {
            this.exitCode = exitCode;
            this.output = output;
        }
    }

    private static String readAll(InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buff = new byte[8192];
        int n;
        while ((n = in.read(buff)) > 0) {
            out.write(buff, 0, n);
        }
        in.close();
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }
}
