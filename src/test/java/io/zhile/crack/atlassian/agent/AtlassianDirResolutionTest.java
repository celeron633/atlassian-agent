package io.zhile.crack.atlassian.agent;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

/**
 * ATLASSIAN_DIR 解析规则:环境变量优先,配置文件回退。
 */
public class AtlassianDirResolutionTest {

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    private File jarDir;

    @Before
    public void setUp() throws Exception {
        jarDir = folder.newFolder("agent-home");
    }

    private void writeConf(String content) throws Exception {
        Files.write(new File(jarDir, KeyTransformer.CONFIG_FILE_NAME).toPath(),
                content.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    public void envTakesPrecedenceOverFile() throws Exception {
        writeConf("ATLASSIAN_DIR=/from/file");
        assertEquals("/from/env", KeyTransformer.resolveAtlassianDir("/from/env", jarDir));
    }

    @Test
    public void blankEnvFallsBackToFile() throws Exception {
        writeConf("ATLASSIAN_DIR=/from/file");
        assertEquals("/from/file", KeyTransformer.resolveAtlassianDir("   ", jarDir));
        assertEquals("/from/file", KeyTransformer.resolveAtlassianDir(null, jarDir));
    }

    @Test
    public void envTrimmed() {
        assertEquals("/some/path", KeyTransformer.resolveAtlassianDir("  /some/path  ", jarDir));
    }

    @Test
    public void windowsBackslashesPreserved() throws Exception {
        writeConf("ATLASSIAN_DIR=D:\\jira\\atlassian-jira\\WEB-INF\\lib");
        assertEquals("D:\\jira\\atlassian-jira\\WEB-INF\\lib",
                KeyTransformer.resolveAtlassianDir(null, jarDir));
    }

    @Test
    public void commentsAndBlankLinesIgnored() throws Exception {
        writeConf("# comment\n! another\n\n  ATLASSIAN_DIR = /from/file  \n");
        assertEquals("/from/file", KeyTransformer.resolveAtlassianDir(null, jarDir));
    }

    @Test
    public void otherKeysIgnored() throws Exception {
        writeConf("OTHER_DIR=/wrong\nATLASSIAN_DIR=/right");
        assertEquals("/right", KeyTransformer.resolveAtlassianDir(null, jarDir));
    }

    @Test
    public void noEnvNoFileReturnsNull() {
        assertNull(KeyTransformer.resolveAtlassianDir(null, jarDir));
    }

    @Test
    public void nullJarDirWithNoEnvReturnsNull() {
        assertNull(KeyTransformer.resolveAtlassianDir(null, null));
    }

    @Test
    public void firstMatchingKeyWins() throws Exception {
        writeConf("ATLASSIAN_DIR=/first\nATLASSIAN_DIR=/second");
        assertEquals("/first", KeyTransformer.resolveAtlassianDir(null, jarDir));
    }
}