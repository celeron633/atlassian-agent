package io.zhile.crack.atlassian.agent;

import javassist.ByteArrayClassPath;
import javassist.ClassPool;
import org.junit.Assume;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.util.jar.JarFile;
import java.util.zip.ZipEntry;

import static org.junit.Assert.assertArrayEquals;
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