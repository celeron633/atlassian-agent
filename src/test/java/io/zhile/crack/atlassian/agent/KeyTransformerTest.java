package io.zhile.crack.atlassian.agent;

import io.zhile.crack.atlassian.TestSupport;
import javassist.ByteArrayClassPath;
import javassist.ClassPool;
import org.junit.Assume;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.lang.instrument.IllegalClassFormatException;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.jar.JarFile;
import java.util.zip.ZipEntry;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertTrue;

/**
 * 两个 hook 的字节码改写:
 * hook 1 - java.security.spec.EncodedKeySpec 公钥替换;
 * hook 2 - Version2LicenseDecoder 校验绕过(ATLASSIAN_DIR 仅用于定位测试用 lib 目录,
 * 未设置时跳过;改写本身通过 ClassLoader 验证,不依赖 ATLASSIAN_DIR)。
 */
public class KeyTransformerTest {

    private final KeyTransformer transformer = new KeyTransformer();

    @Test
    public void unrelatedClassUntouched() throws Exception {
        byte[] in = new byte[]{1, 2, 3};
        assertArrayEquals(in, transformer.transform(null, "java/lang/String", null, null, in));
    }

    @Test
    public void encodedKeySpecGetsKeySwapFields() throws Exception {
        byte[] original = readClassBytes(getClass().getClassLoader()
                .getResourceAsStream("java/security/spec/EncodedKeySpec.class"));
        byte[] out = transformer.transform(null, "java/security/spec/EncodedKeySpec", null, null, original);

        assertNotNull(out);
        assertTrue(out.length != original.length);
        String asText = new String(out, StandardCharsets.ISO_8859_1);
        assertTrue(asText.contains("__h_ok"));
        assertTrue(asText.contains("__h_nk"));

        ClassPool cp = new ClassPool(true);
        cp.insertClassPath(new ByteArrayClassPath("java.security.spec.EncodedKeySpec", out));
        assertNotNull(cp.get("java.security.spec.EncodedKeySpec").getField("__h_ok"));
        assertNotNull(cp.get("java.security.spec.EncodedKeySpec").getField("__h_nk"));
    }

    @Test
    public void licenseDecoderVerificationBypassed() throws Exception {
        String libDir = KeyTransformer.resolveAtlassianDir(System.getenv("ATLASSIAN_DIR"), null);
        Assume.assumeTrue("set ATLASSIAN_DIR to run this test", libDir != null && new File(libDir).isDirectory());

        byte[] original = readExtrasClassBytes(new File(libDir),
                "com/atlassian/extras/decoder/v2/Version2LicenseDecoder.class");

        // 用只含 lib 目录 jar 的独立 ClassLoader 验证 hook 2 不再依赖 ATLASSIAN_DIR
        File[] libJars = new File(libDir).listFiles((d, name) -> name.endsWith(".jar"));
        assertNotNull(libJars);
        URL[] urls = new URL[libJars.length];
        for (int i = 0; i < libJars.length; i++) {
            urls[i] = libJars[i].toURI().toURL();
        }
        byte[] out;
        try (URLClassLoader loader = new URLClassLoader(urls, null)) {
            out = transformer.transform(loader, "com/atlassian/extras/decoder/v2/Version2LicenseDecoder",
                    null, null, original);
        }

        assertNotNull(out);
        assertNotSame(original, out);
        String asText = new String(out, StandardCharsets.ISO_8859_1);
        assertTrue(asText.contains("skip license hash check"));
        assertTrue(asText.contains("skip verify the license"));
    }

    /**
     * hook 1 独立 ClassPool + detach 的回归:重复 transform 同一份字节码必须得到
     * 完全一致的结果(状态不滞留、不互相干扰)。
     */
    @Test
    public void repeatedTransformIsDeterministic() throws Exception {
        byte[] original = readClassBytes(getClass().getClassLoader()
                .getResourceAsStream("java/security/spec/EncodedKeySpec.class"));

        byte[] first = transformer.transform(null, "java/security/spec/EncodedKeySpec", null, null, original);
        byte[] second = transformer.transform(null, "java/security/spec/EncodedKeySpec", null, null, original);

        assertArrayEquals(first, second);
    }

    /**
     * hook 1 并发回归:多线程同时 transform 不应抛异常、结果必须一致
     * (共享 ClassPool.getDefault() 时代会竞争/状态串扰)。
     */
    @Test
    public void concurrentTransformsAreStable() throws Exception {
        byte[] original = readClassBytes(getClass().getClassLoader()
                .getResourceAsStream("java/security/spec/EncodedKeySpec.class"));

        int threads = 8;
        int iterations = 25;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        List<Future<byte[]>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    byte[] last = null;
                    for (int j = 0; j < iterations; j++) {
                        last = transformer.transform(null, "java/security/spec/EncodedKeySpec", null, null, original);
                    }
                    return last;
                }));
            }
            byte[] expected = null;
            for (Future<byte[]> f : futures) {
                byte[] out = f.get(60, TimeUnit.SECONDS);
                assertNotNull(out);
                assertTrue(new String(out, StandardCharsets.ISO_8859_1).contains("__h_nk"));
                if (expected == null) {
                    expected = out;
                } else {
                    assertArrayEquals(expected, out);
                }
            }
        } finally {
            pool.shutdownNow();
        }
    }

    /**
     * hook 2 并发回归:ClassLoader 路径下多线程 transform 同样必须稳定一致。
     */
    @Test
    public void concurrentLicenseDecoderTransformsAreStable() throws Exception {
        String libDir = KeyTransformer.resolveAtlassianDir(System.getenv("ATLASSIAN_DIR"), null);
        Assume.assumeTrue("set ATLASSIAN_DIR to run this test", libDir != null && new File(libDir).isDirectory());

        byte[] original = readExtrasClassBytes(new File(libDir),
                "com/atlassian/extras/decoder/v2/Version2LicenseDecoder.class");
        File[] libJars = new File(libDir).listFiles((d, name) -> name.endsWith(".jar"));
        assertNotNull(libJars);
        URL[] urls = new URL[libJars.length];
        for (int i = 0; i < libJars.length; i++) {
            urls[i] = libJars[i].toURI().toURL();
        }

        int threads = 4;
        int iterations = 3;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        List<Future<byte[]>> futures = new ArrayList<>();
        try (URLClassLoader loader = new URLClassLoader(urls, null)) {
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    byte[] last = null;
                    for (int j = 0; j < iterations; j++) {
                        last = transformer.transform(loader, "com/atlassian/extras/decoder/v2/Version2LicenseDecoder",
                                null, null, original);
                    }
                    return last;
                }));
            }
            byte[] expected = null;
            for (Future<byte[]> f : futures) {
                byte[] out = f.get(60, TimeUnit.SECONDS);
                assertNotNull(out);
                assertTrue(new String(out, StandardCharsets.ISO_8859_1).contains("skip verify the license"));
                if (expected == null) {
                    expected = out;
                } else {
                    assertArrayEquals(expected, out);
                }
            }
        } finally {
            pool.shutdownNow();
        }
    }

    /**
     * 异常包装必须保证 message 非 null:无 message 的异常回退到 toString(),
     * 有 message 的原样保留。
     */
    @Test
    public void illegalClassFormatMessageIsNeverNull() throws Exception {
        Method m = KeyTransformer.class.getDeclaredMethod("illegalClassFormat", Exception.class);
        m.setAccessible(true);

        IllegalClassFormatException wrapped =
                (IllegalClassFormatException) m.invoke(null, new RuntimeException());
        assertNotNull(wrapped.getMessage());
        assertTrue(wrapped.getMessage(), wrapped.getMessage().contains("RuntimeException"));

        IllegalClassFormatException kept =
                (IllegalClassFormatException) m.invoke(null, new RuntimeException("boom"));
        assertEquals("boom", kept.getMessage());
    }

    /**
     * ATLASSIAN_DIR 指向不存在目录时,hook 2 必须抛带明确信息的
     * IllegalClassFormatException(不再是 message 为 null 的 NPE)。
     * 环境变量只能在子 JVM 里设置,故用子 JVM 跑 MissingDirErrorHarness。
     */
    @Test
    public void missingAtlassianDirFailsWithExplicitMessage() throws Exception {
        File agentJar = TestSupport.locateAgentJar();
        Assume.assumeTrue("run tests against the fat jar or set -Datlassian.agent.jar", agentJar != null);

        File missing = new File(System.getProperty("java.io.tmpdir"), "aa-missing-dir-" + System.nanoTime());
        assertTrue("precondition failed: " + missing, !missing.exists());

        List<String> cmd = new ArrayList<>(Arrays.asList(
                TestSupport.javaExecutable().getAbsolutePath(),
                "-cp", System.getProperty("java.class.path"),
                MissingDirErrorHarness.class.getName()));
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.environment().put("ATLASSIAN_DIR", missing.getAbsolutePath());
        TestSupport.Result result = TestSupport.run(pb);

        String detail = "exit=" + result.exitCode + "\n" + result.output;
        assertTrue(detail, result.output.contains("HARNESS message:"));
        assertTrue(detail, result.output.contains("does not exist or is not a directory"));
        assertTrue(detail, result.output.contains(missing.getAbsolutePath()));
    }

    private static byte[] readExtrasClassBytes(File libDir, String entryName) throws Exception {
        for (File jar : libDir.listFiles((d, name) -> name.endsWith(".jar"))) {
            try (JarFile jf = new JarFile(jar)) {
                ZipEntry entry = jf.getEntry(entryName);
                if (entry != null) {
                    return readClassBytes(jf.getInputStream(entry));
                }
            }
        }
        throw new IllegalStateException(entryName + " not found under " + libDir);
    }

    private static byte[] readClassBytes(InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buff = new byte[8192];
        int n;
        while ((n = in.read(buff)) > 0) {
            out.write(buff, 0, n);
        }
        in.close();
        return out.toByteArray();
    }
}