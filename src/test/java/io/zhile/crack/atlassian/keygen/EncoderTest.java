package io.zhile.crack.atlassian.keygen;

import io.zhile.crack.atlassian.license.products.JIRASoftware;
import io.zhile.crack.atlassian.utils.Base64;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.zip.InflaterInputStream;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * keygen 许可证编码格式:JIRASoftware 属性文本 -> deflate -> 5 字节前缀 -> 签名 ->
 * base64 + X02 + base31 长度后缀。
 */
public class EncoderTest {

    private static final byte[] LICENSE_PREFIX = {13, 14, 12, 10, 15};

    private String generateLicense() throws Exception {
        JIRASoftware product = new JIRASoftware("tester", "test@example.com", "TEST-SERVER-ID", "TestOrg", false);
        product.init();
        return Encoder.encode(product.toString());
    }

    @Test
    public void licenseEndsWithBase31Length() throws Exception {
        String license = generateLicense().replaceAll("\\s", "");
        int idx = license.lastIndexOf("X02");
        assertTrue(idx > 0);
        String body = license.substring(0, idx);
        int declaredLength = Integer.parseInt(license.substring(idx + 3), 31);
        assertEquals(body.length(), declaredLength);
    }

    @Test
    public void payloadRoundTripsToLicenseText() throws Exception {
        // 必须用同一个 product:init() 里 LID/SEN 取自 System.currentTimeMillis(),
        // 两次生成会得到不同的许可证文本
        JIRASoftware product = new JIRASoftware("tester", "test@example.com", "TEST-SERVER-ID", "TestOrg", false);
        product.init();
        String licenseText = product.toString();
        String license = Encoder.encode(licenseText).replaceAll("\\s", "");
        byte[] packed = Base64.decode(license.substring(0, license.lastIndexOf("X02")));

        DataInputStream dIn = new DataInputStream(new ByteArrayInputStream(packed));
        int textLength = dIn.readInt();
        byte[] text = new byte[textLength];
        dIn.readFully(text);
        byte[] signature = new byte[packed.length - 4 - textLength];
        dIn.readFully(signature);

        assertArrayEquals(LICENSE_PREFIX, Arrays.copyOf(text, 5));
        assertTrue("signature expected, got " + signature.length + " bytes", signature.length > 0);

        byte[] inflated = readAll(new InflaterInputStream(new ByteArrayInputStream(
                Arrays.copyOfRange(text, 5, textLength))));
        assertEquals(licenseText, new String(inflated, StandardCharsets.UTF_8));
    }

    private static byte[] readAll(java.io.InputStream in) throws Exception {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buff = new byte[8192];
        int n;
        while ((n = in.read(buff)) > 0) {
            out.write(buff, 0, n);
        }
        in.close();
        return out.toByteArray();
    }
}