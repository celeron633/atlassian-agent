package io.zhile.crack.atlassian.agent;

import io.zhile.crack.atlassian.e2e.E2EDecodeHarness;
import org.junit.Assume;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertTrue;

/**
 * 端到端:以 -javaagent 启动子 JVM,验证公钥替换 + 许可证解码全流程。
 * 子 JVM 故意不设 ATLASSIAN_DIR,验证 hook 2 通过 ClassLoader 定位类。
 * 前提:测试类由 agent fat jar 加载(或 -Datlassian.agent.jar=<jar> 指定),
 * 且 ATLASSIAN_DIR(环境变量或配置文件)指向真实 WEB-INF/lib(用于构造子 JVM
 * classpath);否则跳过。
 */
public class AgentE2ETest {

    @Test
    public void agentDecodesGeneratedLicenseEndToEnd() throws Exception {
        File agentJar = locateAgentJar();
        Assume.assumeTrue("run tests against the fat jar or set -Datlassian.agent.jar", agentJar != null);

        String libDir = KeyTransformer.resolveAtlassianDir(System.getenv("ATLASSIAN_DIR"), null);
        Assume.assumeTrue("set ATLASSIAN_DIR to run this test", libDir != null && new File(libDir).isDirectory());

        String classpath = System.getProperty("java.class.path")
                + File.pathSeparator + libDir + File.separator + "*";

        List<String> cmd = new ArrayList<>(Arrays.asList(
                javaExecutable().getAbsolutePath(),
                "-javaagent:" + agentJar.getAbsolutePath(),
                "-cp", classpath,
                E2EDecodeHarness.class.getName()));

        // 子 JVM 不设 ATLASSIAN_DIR:hook 2 必须通过 ClassLoader 定位类,
        // 回归 Jira 11 未配置 ATLASSIAN_DIR 时出现伪造许可证横幅的场景
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.environment().remove("ATLASSIAN_DIR");
        Process process = pb.redirectErrorStream(true).start();
        String output = readAll(process.getInputStream());
        int exitCode = process.waitFor();

        assertTrue("exit=" + exitCode + "\n" + output, exitCode == 0);
        assertTrue(output, output.contains("HOOK1 public-key swap: true"));
        assertTrue(output, output.contains("DECODE OK (default decoder)"));
        assertTrue(output, output.contains("DECODE OK (strict decoder true,true)"));
    }

    private static File locateAgentJar() {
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

    private static File javaExecutable() {
        return new File(System.getProperty("java.home"),
                "bin" + File.separator + (File.separatorChar == '\\' ? "java.exe" : "java"));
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