package io.zhile.crack.atlassian.e2e;

import io.zhile.crack.atlassian.keygen.Encoder;
import io.zhile.crack.atlassian.license.products.JIRASoftware;
import io.zhile.crack.atlassian.utils.Base64;

import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.Properties;

/**
 * 在挂了 -javaagent 的 JVM 里运行的端到端载体:验证公钥替换 hook 生效,
 * 并用真实 extras 解码器解码 keygen 产出的许可证(默认 + 严格模式)。
 * 由 AgentE2ETest 以子进程方式启动;退出码 0 = 全部通过。
 */
public class E2EDecodeHarness {

    private static final String ATLAS_OK_B64 = "MIIBuDCCASwGByqGSM44BAEwggEfAoGBAP1/U4EddRIpUt9KnC7s5Of2EbdSPO9EAMMeP4C2USZpRV1AIlH7WT2NWPq/xfW6MPbLm1Vs14E7gB00b/JmYLdrmVClpJ+f6AR7ECLCT7up1/63xhv4O1fnxqimFQ8E+4P208UewwI1VBNaFpEy9nXzrith1yrv8iIDGZ3RSAHHAhUAl2BQjxUjC8yykrmCouuEC/BYHPUCgYEA9+GghdabPd7LvKtcNrhXuXmUr7v6OuqC+VdMCz0HgmdRWVeOutRZT+ZxBxCBgLRJFnEj6EwoFhO3zwkyjMim4TwWeotUfI0o4KOuHiuzpnWRbqN/C/ohNWLx+2J6ASQ7zKTxvqhRkImog9/hWuWfBpKLZl6Ae1UlZAFMO/7PSSoDgYUAAoGBAIvfweZvmGo5otwawI3no7Udanxal3hX2haw962KL/nHQrnC4FG2PvUFf34OecSK1KtHDPQoSQ+DHrfdf6vKUJphw0Kn3gXm4LS8VK/LrY7on/wh2iUobS2XlhuIqEc5mLAUu9Hd+1qxsQkQ50d0lzKrnDqPsM0WA9htkdJJw2nS";
    private static final String AGENT_NK_B64 = "MIIBuDCCASwGByqGSM44BAEwggEfAoGBAP1/U4EddRIpUt9KnC7s5Of2EbdSPO9EAMMeP4C2USZpRV1AIlH7WT2NWPq/xfW6MPbLm1Vs14E7gB00b/JmYLdrmVClpJ+f6AR7ECLCT7up1/63xhv4O1fnxqimFQ8E+4P208UewwI1VBNaFpEy9nXzrith1yrv8iIDGZ3RSAHHAhUAl2BQjxUjC8yykrmCouuEC/BYHPUCgYEA9+GghdabPd7LvKtcNrhXuXmUr7v6OuqC+VdMCz0HgmdRWVeOutRZT+ZxBxCBgLRJFnEj6EwoFhO3zwkyjMim4TwWeotUfI0o4KOuHiuzpnWRbqN/C/ohNWLx+2J6ASQ7zKTxvqhRkImog9/hWuWfBpKLZl6Ae1UlZAFMO/7PSSoDgYUAAoGBAO0DidNibJHhtgxAnM9NszURYU25CVLAlwFdOWhiUkjrjOY459ObRZDVd35hQmN/cCLkDox7y2InJE6PDWfbx9BsgPmPvH75yKgPs3B8pClQVkgIpJp08R59hoZabYuvm7mxCyDGTl2lbrOi0a3j4vM5OoCWKQjIEZ28OpjTyCr3";

    public static void main(String[] args) {
        try {
            run();
        } catch (Throwable t) {
            t.printStackTrace();
            System.exit(1);
        }
    }

    private static void run() throws Exception {
        // hook 1:公钥替换
        PublicKey pub = KeyFactory.getInstance("DSA")
                .generatePublic(new X509EncodedKeySpec(Base64.decode(ATLAS_OK_B64)));
        boolean swapped = Arrays.equals(pub.getEncoded(), Base64.decode(AGENT_NK_B64));
        System.out.println("HOOK1 public-key swap: " + swapped);
        if (!swapped) {
            System.exit(2);
        }

        // hook 2:生成并解码许可证(默认解码器 + 伪造检测用的严格解码器)
        // 解码器类来自 ATLASSIAN_DIR 指向的 extras jar,用反射避免编译期依赖
        JIRASoftware product = new JIRASoftware("tester", "test@example.com", "TEST-SERVER-ID", "TestOrg", false);
        product.init();
        String license = Encoder.encode(product.toString());

        Class<?> decoderClass = Class.forName("com.atlassian.extras.decoder.v2.Version2LicenseDecoder");

        Object decoder = decoderClass.getDeclaredConstructor().newInstance();
        Properties props = (Properties) decoderClass.getMethod("decode", String.class).invoke(decoder, license);
        System.out.println("DECODE OK (default decoder), " + props.size() + " properties");

        Object strict = decoderClass.getConstructor(boolean.class, boolean.class).newInstance(true, true);
        Properties strictProps = (Properties) decoderClass.getMethod("decode", String.class).invoke(strict, license);
        System.out.println("DECODE OK (strict decoder true,true), " + strictProps.size() + " properties");
    }
}