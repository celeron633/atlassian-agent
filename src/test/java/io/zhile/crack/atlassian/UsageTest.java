package io.zhile.crack.atlassian;

import org.junit.Assume;
import org.junit.Test;

import java.io.File;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Usage keygen 入口的 UX:self 路径解码、退出码与版本号显示。
 * CLI 场景以子 JVM 运行 fat jar(或 -Datlassian.agent.jar=<jar> 指定),否则跳过。
 */
public class UsageTest {

    @Test
    public void selfPathHasNoUrlEscapes() throws Exception {
        Method m = Usage.class.getDeclaredMethod("selfPath");
        m.setAccessible(true);
        String selfPath = (String) m.invoke(null);

        assertNotNull(selfPath);
        assertFalse(selfPath, selfPath.contains("%20"));
        if (File.separatorChar == '\\') {
            assertFalse(selfPath, selfPath.startsWith("/"));
        }
    }

    @Test
    public void helpExitsZero() throws Exception {
        File agentJar = TestSupport.locateAgentJar();
        Assume.assumeTrue("run tests against the fat jar or set -Datlassian.agent.jar", agentJar != null);

        TestSupport.Result h = TestSupport.run(cli(agentJar, "-h"));
        assertEquals("exit=" + h.exitCode + "\n" + h.output, 0, h.exitCode);
        assertTrue(h.output, h.output.contains("KeyGen usage"));
        // 帮助带版本号:atlassian-agent version <非空 token>
        assertTrue(h.output, h.output.matches("(?s).*atlassian-agent version \\S.*"));

        TestSupport.Result longHelp = TestSupport.run(cli(agentJar, "--help"));
        assertEquals("exit=" + longHelp.exitCode + "\n" + longHelp.output, 0, longHelp.exitCode);

        // -h 优先于必填参数检查:即使缺少其他必填参数也打印帮助并以 0 退出
        TestSupport.Result mixed = TestSupport.run(cli(agentJar, "-p", "jira", "-h"));
        assertEquals("exit=" + mixed.exitCode + "\n" + mixed.output, 0, mixed.exitCode);
    }

    @Test
    public void versionIsNeverEmpty() {
        // manifest 未写入时回退 git,再兜底 "dev":任何情况下都不为 null/空
        String version = Usage.version();
        assertNotNull(version);
        assertFalse(version.isEmpty());
    }

    @Test
    public void missingRequiredArgsExitOne() throws Exception {
        File agentJar = TestSupport.locateAgentJar();
        Assume.assumeTrue("run tests against the fat jar or set -Datlassian.agent.jar", agentJar != null);

        TestSupport.Result result = TestSupport.run(cli(agentJar));
        assertEquals("exit=" + result.exitCode + "\n" + result.output, 1, result.exitCode);
        assertTrue(result.output, result.output.contains("KeyGen usage"));
    }

    @Test
    public void generateLicenseExitsZero() throws Exception {
        File agentJar = TestSupport.locateAgentJar();
        Assume.assumeTrue("run tests against the fat jar or set -Datlassian.agent.jar", agentJar != null);

        TestSupport.Result result = TestSupport.run(cli(agentJar,
                "-p", "jira", "-s", "JIRA123", "-m", "test@example.com", "-o", "testorg"));
        assertEquals("exit=" + result.exitCode + "\n" + result.output, 0, result.exitCode);
        assertTrue(result.output, result.output.contains("Your license code"));
    }

    private static ProcessBuilder cli(File agentJar, String... args) {
        List<String> cmd = new ArrayList<>(Arrays.asList(
                TestSupport.javaExecutable().getAbsolutePath(),
                "-jar", agentJar.getAbsolutePath()));
        cmd.addAll(Arrays.asList(args));
        return new ProcessBuilder(cmd);
    }
}
