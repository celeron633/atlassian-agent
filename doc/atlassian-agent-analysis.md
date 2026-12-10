# Atlassian Agent 功能与执行流程分析

> 分析对象：`D:\code\atlassian-agent`（master 分支，最新提交 `95e6a7d` "环境变量传入"）
>
> 本项目是 [pengzhile/atlassian-agent](https://github.com/pengzhile/atlassian-agent) 的一个 fork，主要增加了 Docker 部署说明，并把 Agent 中产品 lib 路径的来源从 `BIN_DIR` 推导改成了显式环境变量 `ATLASSIAN_DIR`。
>
> **声明**：该工具用于绕过 Atlassian 商业软件的许可证校验，仅供个人学习研究。商业使用请购买正版授权。

---

## 目录

1. 项目概览
2. KeyGen 执行流程（离线）
3. Agent 执行流程（详细）
4. 各产品差异
5. 部署方式
6. 限制与风险
7. 附录：license 二进制格式
8. 附录：关键代码索引

---

## 1. 项目概览

### 1.1 定位

这是一个用 Java 编写的 **许可证生成器（KeyGen）+ 运行时字节码注入器（Java Agent）**，目标是让 Atlassian 服务端产品（JIRA、Confluence、Bitbucket、Bamboo、Crowd、FishEye、Crucible 以及插件）通过其自带的 license 校验。

它不是“替换某个 class 文件”的传统破解，而是：

- **离线**生成一份格式合法、签名合法的 license；
- **运行时**修改目标 JVM 中的两个类，让产品用自己的公钥验证这份 license 时“恰好”通过。

### 1.2 两个入口的协作关系

同一个 jar 通过 manifest 声明了两个入口（`pom.xml:44-55`）：

| 入口 | manifest 配置 | 触发方式 | 作用 |
|---|---|---|---|
| `io.zhile.crack.atlassian.Usage` | `Main-Class` | `java -jar atlassian-agent.jar` | KeyGen：生成激活码 |
| `io.zhile.crack.atlassian.agent.Agent` | `Premain-Class` | `-javaagent:atlassian-agent.jar` | Agent：篡改许可证校验 |

两者共享同一套密钥材料：

- `Encoder` 用硬编码的 **DSA 私钥** 给 license 签名（`Encoder.java:22`）；
- `KeyTransformer` 把产品内置的 **Atlassian DSA 公钥** 替换成与该私钥配对的 **新公钥**（`KeyTransformer.java:59-62`）。

因此，**KeyGen 生成的 license 只对加载了 Agent 的 JVM 有效**；单用 KeyGen 而不挂 Agent，原厂产品验签会失败。

### 1.3 代码结构

```
src/main/java/io/zhile/crack/atlassian/
├── Usage.java                    # KeyGen CLI 入口：参数解析 + 产品分发
├── agent/
│   ├── Agent.java                # Java Agent 入口：注册 ClassFileTransformer
│   └── KeyTransformer.java       # 核心：改写 JDK 公钥类和产品的 license 解码器
├── keygen/
│   └── Encoder.java              # license 序列化：压缩 → 加前缀 → DSA 签名 → Base64
├── license/
│   ├── LicenseProperty.java      # 许可证属性模型（抽象基类）
│   ├── LicenseType.java          # COMMERCIAL/STARTER/... 枚举
│   ├── LicenseEdition.java       # BASIC/STANDARD/.../UNLIMITED 枚举
│   └── products/                 # 每类产品的属性差异（多态）
│       ├── Plugin.java           # 插件基类
│       ├── ThirdPlugin.java      # 第三方插件
│       ├── Confluence.java / JIRASoftware.java / Bitbucket.java / ...
└── utils/
    └── Base64.java               # JAXB Base64 封装（兼容 Java 8+）
```

### 1.4 构建与产物

`pom.xml` 使用 Maven 编译（Java 8），`maven-assembly-plugin` 打出带依赖的胖包：

- `target/atlassian-agent.jar` —— 瘦包，**不要用**；
- `target/atlassian-agent-jar-with-dependencies.jar` —— 实际使用的包，内含 Javassist、commons-cli、JAXB 等依赖。

关键依赖：

| 依赖 | 用途 |
|---|---|
| `org.javassist:javassist:3.21.0-GA` | 运行时改写字节码 |
| `commons-cli:1.4` | KeyGen 命令行参数解析 |
| `javax.xml.bind:jaxb-api` + `activation` | `DatatypeConverter` Base64（Java 8 之后被移出 JDK） |

---

## 2. KeyGen 执行流程（离线）

### 2.1 命令行参数

`Usage.main()` 注册了以下参数（`Usage.java:60-66`）：

| 参数 | 长参数 | 必填 | 含义 |
|---|---|---|---|
| `-p` | `--product` | 是 | 产品代码，如 `conf`、`jira`、`bitbucket`，或第三方插件 key |
| `-s` | `--serverid` | 是 | 产品安装时显示的 Server ID，如 `AAAA-BBBB-CCCC-DDDD` |
| `-m` | `--mail` | 是 | 联系人邮箱 |
| `-o` | `--organisation` | 是 | 组织名称 |
| `-n` | `--name` | 否 | 联系人姓名，默认等于邮箱 |
| `-d` | `--datacenter` | 否 | 生成 Data Center 授权 |
| `-h` | `--help` | 否 | 打印帮助 |

示例：

```bash
java -jar atlassian-agent.jar -p conf -m aaa@bbb.com -n my_name \
     -o https://zhile.io -s ABCD-1234-EFGH-5678
```

### 2.2 产品分发

`Usage.runCommand()` 根据 `-p` 的取值实例化对应的 `LicenseProperty` 子类（`Usage.java:109-156`）：

- 已知产品：`conf` → `Confluence`、`jira` → `JIRASoftware`、`bitbucket` → `Bitbucket`……
- **未知值一律按第三方插件处理**：实例化 `ThirdPlugin`，并把 `-p` 的原值设为产品名（如 `-p com.gliffy.integration.confluence`）。

### 2.3 许可证属性构造

`LicenseProperty.init()`（`LicenseProperty.java:37-61`）构造一份“无限期、无限用户、商业版”的属性表：

| 属性 | 值 |
|---|---|
| `active` | `true` |
| `LicenseTypeName` | `COMMERCIAL` |
| `NumberOfUsers` | `-1`（不限） |
| `LicenseExpiryDate` / `MaintenanceExpiryDate` | `3771590399000L` → **2089-07-07** |
| `Evaluation` | `false` |
| `SEN` / `LicenseID` | 基于当前时间生成 |
| `Description` | `Unlimited license by https://zhile.io` |
| `ServerID` | 用户传入的 `-s` |

子类在此基础上追加产品特有字段：

- `JIRASoftware`：产品名 `jira.product.jira-software`，额外写 `jira.*` 和 `greenhopper.*` 前缀的 edition、users、active 等（`JIRASoftware.java:22-73`）；
- `Bitbucket`：产品名是历史名 **`stash`**（`Bitbucket.java:20-22`）；
- `Bamboo`：不设用户数，改为 Local/Remote Agent 数、Plan 数（`Bamboo.java:17-50`）；
- `Plugin` 基类：删除 `LicenseID`、设置 `<产品>.enterprise=true`（`Plugin.java:20-25`）；
- `ThirdPlugin`：`LicenseTypeName` 不带产品前缀（`ThirdPlugin.java:26-29`）；
- `Training`：额外 `Subscription=true`；`Capture`：产品名 `bonfire`。

若传入 `-d`，还会追加 `<产品>.DataCenter=true` 和 `Subscription=true`（`LicenseProperty.java:127-135`）。

最终 `toString()` 把属性 Map 序列化成 license 明文（`LicenseProperty.java:142-158`）：

```
#Tue Nov 10 15:00:00 CST 2026
conf.active=true
conf.LicenseTypeName=COMMERCIAL
...
```

### 2.4 编码与签名

`Encoder.encode()`（`Encoder.java:35-50`）完成四步：

```text
license 明文
   │  DeflaterInputStream（zlib 压缩）
   ▼
压缩数据
   │  前面加 5 字节魔数：13,14,12,10,15
   ▼
text = [13 14 12 10 15][compressed...]
   │  SHA1withDSA + 内置私钥签名
   ▼
[4 字节大端 int: text.length][text][DSA 签名]
   │  Base64
   ▼
Base64 字符串 + "X02" + Integer.toString(base64长度, 31)
   │  每 76 字符换行
   ▼
最终激活码
```

要点：

1. **5 字节前缀**是 Atlassian v2 license 的魔数；
2. **签名对象是 `前缀 + 压缩数据`**，不是明文；
3. 尾部 `X02` 表示 license 版本 2，后面的 base31 数字是 Base64 载荷长度，供产品 `canDecode` 做格式检查（`Encoder.java:72-81`）；
4. 私钥硬编码在源码里，意味着**所有使用该 jar 的人共享同一对密钥**。

### 2.5 输出

`Usage.runCommand()` 调用 `property.init()` → `Encoder.encode()`，把结果打印到终端（`Usage.java:158-166`）。整个 KeyGen 过程**不访问网络、不接触产品**，纯离线计算。

---

## 3. Agent 执行流程（详细）

Agent 是整个方案真正“破解”的部分。它利用 JVM 的 Instrumentation 机制，在类被加载时用 Javassist 生成新的字节码替换原始字节码。

### 3.0 总览

Agent 只做两件事，对应两个被改写的类：

| 被改写类 | 所在 ClassLoader | 改写内容 | 目的 |
|---|---|---|---|
| `java.security.spec.EncodedKeySpec` | Bootstrap | 构造器里把 Atlassian 公钥替换成攻击者公钥 | 让产品用“错”的公钥验签 |
| `com.atlassian.extras.decoder.v2.Version2LicenseDecoder` | Webapp | 置空 `verifyLicenseHash`，重写 `checkAndGetLicenseText` | 跳过新版产品的哈希/签名校验 |

两者关系：**A 是通用后门，B 是针对新版本额外防护的补丁**。不同产品/版本上可能只需要其中一个，两个都改可以覆盖绝大多数情况。

### 3.1 阶段一：JVM 启动与 premain

启动命令形如：

```bash
java -javaagent:/path/to/atlassian-agent-jar-with-dependencies.jar \
     -jar atlassian-product.jar ...
# 或通过 JAVA_OPTS 注入
export JAVA_OPTS="-javaagent:/path/to/atlassian-agent.jar ${JAVA_OPTS}"
```

JVM 启动流程：

1. JVM 读取 agent jar 的 manifest，发现 `Premain-Class: io.zhile.crack.atlassian.agent.Agent`；
2. 在目标应用 `main()` **之前**，JVM 加载 `Agent` 类并调用：
   ```java
   public static void premain(String args, Instrumentation inst)
   ```
3. `Agent.premain()` 只做一件事（`Agent.java:11-17`）：
   ```java
   inst.addTransformer(new KeyTransformer());
   ```
4. 注册完成后，Agent 阶段结束，JVM 继续启动目标产品。

关键点：

- `addTransformer(transformer)` 的等价形式是 `addTransformer(transformer, false)`，即 **不支持 retransform**。因此它只对“注册之后才第一次被加载”的类生效；如果某个目标类在 premain 之前已经被加载，就改不到了（实际中两个目标类都晚于 premain 加载）。
- manifest 里还写了 `Can-Redefine-Classes: true`，但代码并没有调用 `redefineClasses`/`retransformClasses`，这个配置在当前实现里**并非必需**。
- 这是纯粹的 **启动期 agent（premain）**，没有 `agentmain`/attach 能力，必须随 JVM 一起启动。

### 3.2 阶段二：类加载回调 transform

注册之后，目标 JVM 每定义一个类（包括 JDK 自己的类），都会回调 `KeyTransformer.transform()`（`KeyTransformer.java:24-36`）。回调在**定义该类的线程上同步执行**，方法返回前类定义会被阻塞。

`transform()` 的逻辑非常简单：

```java
public byte[] transform(ClassLoader loader, String className, Class<?> classBeingRedefined,
                        ProtectionDomain protectionDomain, byte[] classfileBuffer) {
    if (className == null) {
        return classfileBuffer;           // 匿名/隐藏类，不处理
    }

    if (className.equals("java/security/spec/EncodedKeySpec")) {
        return handleKeySpec();           // 目标 A
    } else if (className.equals("com/atlassian/extras/decoder/v2/Version2LicenseDecoder")) {
        return handleLicenseDecoder();    // 目标 B
    }

    return classfileBuffer;               // 其它类原样放行
}
```

细节：

- `className` 是 **斜杠分隔的内部类名**（如 `java/security/spec/EncodedKeySpec`），不是点分名；
- 类加载回调对 **所有 ClassLoader** 生效，包括 Bootstrap ClassLoader（此时 `loader == null`），所以能改到 JDK 类；
- 返回 `classfileBuffer` 表示“不修改”；返回新 `byte[]` 表示用新字节定义类；
- Agent 自身的类（`KeyTransformer` 等）也会经过这里，但因类名不匹配而原样放行；
- 两个分支只在类名完全相等时触发，对每次类加载只多两次字符串比较，性能开销可忽略。

### 3.3 目标 A：改写 `java.security.spec.EncodedKeySpec`

#### 3.3.1 为什么改这里

Atlassian 产品验签时需要把内置的公钥字节（X.509 SubjectPublicKeyInfo）包装成 `X509EncodedKeySpec`（它是 `EncodedKeySpec` 的子类），再交给 `KeyFactory.generatePublic()`：

```java
PublicKey key = KeyFactory.getInstance("DSA")
        .generatePublic(new X509EncodedKeySpec(atlassianPublicKeyBytes));
signature.verify(licenseSignature);
```

`X509EncodedKeySpec` 的构造器会调用父类 `EncodedKeySpec(byte[])`，而父类构造器会把传入的字节数组 **clone 一份存起来**。Agent 就在这个构造器入口处做替换：

- 如果传入的字节 == Atlassian 原始公钥（`__h_ok`），就换成攻击者公钥（`__h_nk`）；
- 后续 `clone()` 存下的就是新公钥，产品毫无察觉。

这样**不需要知道产品里到底哪个类在验签**，只要它用 `EncodedKeySpec` 包装了原始公钥，就一定会命中。

#### 3.3.2 改写步骤

`handleKeySpec()`（`KeyTransformer.java:38-68`）逐行分析：

**第 1 步：拿到 JDK 类的 `CtClass`**

```java
ClassPool cp = ClassPool.getDefault();
CtClass cc = cp.get("java.security.spec.EncodedKeySpec");
```

`ClassPool.getDefault()` 是 Javassist 的全局单例池。这里依赖 Javassist 能从 JDK 中找到该类（Java 8 下没问题）。

**第 2 步：选择 Base64 解码实现**

```java
cp.importPackage("java.util.Arrays");
try {
    Class.forName("java.util.Base64");        // Java 8+
    b64f = "java.util.Base64.getDecoder().decode";
} catch (ClassNotFoundException e) {
    Class.forName("javax.xml.bind.DatatypeConverter");  // Java 7 回退
    b64f = "DatatypeConverter.parseBase64Binary";
}
```

注入的字段初始化代码里要解码两段 Base64 公钥，因此先探测目标 JVM 支持哪种 Base64 API。`Arrays` 的导入是给后面 `Arrays.equals` 用的（Javassist 编译代码片段时需要能解析简单类名）。

**第 3 步：注入两个静态字段**

```java
cc.addField(CtField.make(
    "private static final byte[] __h_ok=" + b64f + "(\"MIIBuDCC...\");", cc));
cc.addField(CtField.make(
    "private static final byte[] __h_nk=" + b64f + "(\"MIIBuDCC...\");", cc));
```

- `__h_ok`：Atlassian 产品内置的公钥（原厂公钥），即“要被替换掉的那个”；
- `__h_nk`：与 `Encoder` 中私钥配对的公钥（"new key"）。

两者都是 DSA 公钥（X.509 编码，Base64 后以 `MIIBuDCC...` 开头）。字段是 `private static final`，随类初始化执行一次。

**第 4 步：在构造器入口插入替换逻辑**

```java
CtConstructor cm = cc.getConstructor("([B)V");
cm.insertBefore(
    "if (Arrays.equals($1, __h_ok)) {" +
    "  $1 = __h_nk;" +
    "  System.out.println(\"============================== agent working ==============================\");" +
    "}");
```

- `$1` 是构造器的第一个参数（`byte[]`）；
- `insertBefore` 在构造方法体开头、`super()` 调用之后插入代码；
- 原始构造器后续执行 `this.encodedKey = encodedKey.clone()`，因此拿到的已经是新公钥；
- 命中时打印 `agent working`，这也是判断 agent 是否生效的标志。

**第 5 步：返回改写后的字节码**

```java
return cc.toBytecode();
```

JVM 用这份字节码完成 `EncodedKeySpec` 的类定义。之后任何 `new EncodedKeySpec(atlassianKeyBytes)` 都会被透明替换。

#### 3.3.3 注入后的等价 Java 源码

如果反编译改写后的 `EncodedKeySpec`，大致等价于：

```java
public class EncodedKeySpec implements KeySpec {
    private static final byte[] __h_ok = java.util.Base64.getDecoder().decode("MIIBuDCC...原厂公钥...");
    private static final byte[] __h_nk = java.util.Base64.getDecoder().decode("MIIBuDCC...新公钥...");
    private final byte[] encodedKey;

    public EncodedKeySpec(byte[] encodedKey) {
        if (java.util.Arrays.equals(encodedKey, __h_ok)) {
            encodedKey = __h_nk;
            System.out.println("============================== agent working ==============================");
        }
        this.encodedKey = encodedKey.clone();
    }

    public byte[] getEncoded() { return this.encodedKey.clone(); }
}
```

#### 3.3.4 细节与注意点

- **只匹配完全相同的字节**：如果 Atlassian 在某个版本更换了内置公钥，`__h_ok` 不匹配，替换就不会发生，需要更新 Agent 中的常量。攻击者自己的密钥对（`__h_nk` + Encoder 私钥）可以保持不变。
- **影响范围是 JVM 全局的**：所有在同一 JVM 中、用这段公钥构造 `EncodedKeySpec` 的代码都会被替换，不仅限于 license 模块。正常业务中这段特定公钥几乎只会出现在 license 验签里。
- **对 Bootstrap 类的限制**：`java.security.spec.EncodedKeySpec` 由 Bootstrap ClassLoader 定义，注入的代码只能引用 Bootstrap 可见的类。`java.util.Base64` 和 Java 7 的 `javax.xml.bind.DatatypeConverter` 都在 JDK 自身内，所以没问题；如果回退路径在 Java 11+ 被触发，就会因 `DatatypeConverter` 不在 JDK 中而失败——不过 Java 8+ 永远走 `java.util.Base64` 分支。
- **Javassist 版本约束**：`ClassPool.getDefault()` 在 Java 9+ 的模块化环境下，对 `java.*` 类的解析可能失败（Javassist 3.21 早于模块系统支持）。这是该 Agent 主要面向 Java 8 运行时的原因之一。
- **不调用 `detach()`**：`CtClass` 会留在单例 `ClassPool` 中。对本项目影响不大，但理论上存在多 ClassLoader 场景下复用缓存字节码/内存增长的问题。

### 3.4 目标 B：改写 `Version2LicenseDecoder`

#### 3.4.1 背景

Atlassian 的 `atlassian-extras-decoder-v2` 负责解析 v2 license。较新版本在原有签名校验之外，又增加了 **license 哈希验证**（README 中提到的“证书哈希验证”）。只替换公钥已经不够，Agent 于是直接改解码器：

- `verifyLicenseHash()` —— 置空；
- `checkAndGetLicenseText()` —— 换成“只做 Base64 解码 + 读长度 + 返回文本”的简化版，**完全跳过签名和哈希校验**。

这就是 README 中“新版本加入证书哈希验证，需要修改 `KeyTransformer#handleLicenseDecoder`，此处已修复”的由来。

#### 3.4.2 构建 ClassPool：`ATLASSIAN_DIR`

`handleLicenseDecoder()`（`KeyTransformer.java:77-145`）第一步需要让 Javassist 找到 `com.atlassian.extras.*` 类，而它们在产品的 lib 目录里，不在 Agent 自己的 classpath 上：

```java
Map<String, String> osEnv = System.getenv();
String atlassianDir = osEnv.get("ATLASSIAN_DIR");
System.out.println("the ATLASSIAN_DIR is：" + atlassianDir);
File libs = new File(atlassianDir);
ClassPool cp = ClassPool.getDefault();

Arrays.stream(Objects.requireNonNull(libs.listFiles()))
      .map(File::getAbsolutePath)
      .forEach(it -> {
          try { cp.insertClassPath(it); }
          catch (Exception e) { e.printStackTrace(); }
      });
```

要点：

- 环境变量 **`ATLASSIAN_DIR` 必须指向产品的 lib 目录**，例如：
  - Confluence：`/opt/atlassian/confluence/confluence/WEB-INF/lib`
  - Bitbucket：`/opt/atlassian/bitbucket/app/WEB-INF/lib`
- 本 fork 的最新提交 `95e6a7d` 就是把原来的 `BIN_DIR.replace("bin", "app/WEB-INF/lib")` 改成读取 `ATLASSIAN_DIR`，以便在 Docker 镜像中显式指定；
- `Objects.requireNonNull(libs.listFiles())` 只在目录不存在时抛 NPE——注意它是**运行时**才报错；
- 目录下每个文件都被 `insertClassPath` 尝试加入（jar 或目录均可）；不是合法 jar/目录的会抛异常并打印，但循环继续；
- `ClassPool.getDefault()` 是单例，插入的 classpath **会累积**，不会被移除。

#### 3.4.3 置空 `verifyLicenseHash()`

```java
CtClass target = cp.getCtClass("com.atlassian.extras.decoder.v2.Version2LicenseDecoder");
CtMethod verifyLicenseHash = target.getDeclaredMethod("verifyLicenseHash");
verifyLicenseHash.setBody("{System.out.println(\"atlassian-agent: skip license hash check\");}");
```

- `getDeclaredMethod` 能找到 private 方法；
- `setBody` 整体替换方法实现，等于把哈希校验变成“只打印一行日志”；
- **如果目标版本没有这个方法**（旧版解码器），`getDeclaredMethod` 抛 `NotFoundException`，整个 `handleLicenseDecoder` 失败（见 3.7 的降级行为）。

#### 3.4.4 重写 `checkAndGetLicenseText()`

```java
CtMethod checkAndGetLicenseText = target.getDeclaredMethod("checkAndGetLicenseText");
checkAndGetLicenseText.setBody(
    "try {" +
    "  byte[] decodedBytes = org.apache.commons.codec.binary.Base64.decodeBase64(" +
    "                           $1.getBytes(StandardCharsets.UTF_8));" +
    "  ByteArrayInputStream in = new ByteArrayInputStream(decodedBytes);" +
    "  DataInputStream dIn = new DataInputStream(in);" +
    "  int textLength = dIn.readInt();" +
    "  byte[] licenseText = new byte[textLength];" +
    "  dIn.read(licenseText);" +
    "  System.out.println(\"atlassian-agent: skip verify the license.\");" +
    "  return licenseText;" +
    "} catch (Exception var10) {" +
    "  throw new LicenseException(var10);" +
    "}");
```

等价 Java 源码：

```java
private byte[] checkAndGetLicenseText(String licenseString) throws LicenseException {
    try {
        byte[] decodedBytes = org.apache.commons.codec.binary.Base64.decodeBase64(
                licenseString.getBytes(StandardCharsets.UTF_8));
        DataInputStream dIn = new DataInputStream(new ByteArrayInputStream(decodedBytes));
        int textLength = dIn.readInt();          // 大端长度（Encoder 写入的 text.length）
        byte[] licenseText = new byte[textLength];
        dIn.read(licenseText);                   // 只取 text，忽略后面的签名
        System.out.println("atlassian-agent: skip verify the license.");
        return licenseText;
    } catch (Exception e) {
        throw new LicenseException(e);
    }
}
```

效果：

- 只解析 Encoder 封装格式中的“长度 + 压缩文本”部分；
- **完全忽略**后面的 DSA 签名，也跳过 `verifyLicenseHash`；
- 结尾的 `X02 + base31 长度` 后缀不会被这个方法读取，但 `canDecode()`（未被修改）仍会检查它，所以 KeyGen 必须继续输出合法后缀；
- 压缩数据仍会由解码器后续逻辑用 `Inflater` 解压，属性解析流程不变。

> 注意：`setBody` 使用的是 Javassist 的源码片段编译，方法签名（返回类型 `byte[]`、参数类型 `String`、抛出的 `LicenseException`）必须与原方法完全匹配，否则编译/查找失败。不同 Atlassian 版本若改过这个方法的签名，Agent 就需要相应调整。

#### 3.4.5 方法改写后的类结构

```text
Version2LicenseDecoder (改写后)
├── canDecode(...)                 # 原样，仍检查 X02 后缀
├── verifyLicenseHash(...)         # 已置空：打印 "skip license hash check"
├── checkAndGetLicenseText(...)    # 已重写：只解 Base64 + 读长度，直接返回
└── decode(...)                    # 原样，继续走解压/解析/构造 License 对象
```

### 3.5 阶段三：license 校验时的完整时序

产品运行中，管理员在“许可证”页面粘贴激活码，触发解码：

```text
Version2LicenseDecoder.decode(licenseString)
   │
   ├─ canDecode(licenseString)            // 未改写：校验 X02 后缀及长度
   │
   ├─ checkAndGetLicenseText(licenseString)   // 【已改写】
   │     ├─ commons-codec Base64 解码
   │     ├─ DataInputStream.readInt() → textLength
   │     ├─ read(textLength 字节)          // 5 字节魔数 + zlib 压缩数据
   │     └─ return licenseText             // 不验签、不验哈希
   │
   ├─ InflaterInputStream 解压             // 得到 #日期\nkey=value... 明文
   ├─ Properties/PropertiesPersister 解析
   ├─ 产品内部构造 License 对象
   │
   └─ （旧版本/其它校验路径）签名验证
         └─ KeyFactory.generatePublic(new X509EncodedKeySpec(<原厂公钥字节>))
               └─ EncodedKeySpec(byte[])  // 【已改写】
                     └─ Arrays.equals(bytes, __h_ok)
                           → true：bytes = __h_nk
                           → 打印 "agent working"
               └─ 用新公钥验证 KeyGen 私钥生成的签名 → 通过
```

最终得到：`COMMERCIAL`、`NumberOfUsers=-1`、到期日 2089-07-07 的许可证。

### 3.6 端到端时序图

```text
[启动阶段]
  java -javaagent:atlassian-agent.jar ...
    │
    ├─ JVM 读取 manifest：Premain-Class = io.zhile.crack.atlassian.agent.Agent
    ├─ Agent.premain(args, inst)
    │     └─ inst.addTransformer(new KeyTransformer())
    └─ 进入目标产品 main()，JVM 继续加载类

[类加载阶段]
  每次 defineClass → KeyTransformer.transform(loader, className, ...)
    │
    ├─ className == "java/security/spec/EncodedKeySpec"
    │     └─ handleKeySpec()
    │           ├─ cp.get(...) 取得 CtClass
    │           ├─ addField __h_ok / __h_nk
    │           ├─ 构造器 insertBefore 公钥替换逻辑
    │           └─ return 改写后的字节码
    │
    ├─ className == ".../Version2LicenseDecoder"
    │     └─ handleLicenseDecoder()
    │           ├─ 读取 ATLASSIAN_DIR，逐文件 insertClassPath
    │           ├─ setBody(verifyLicenseHash) = 空
    │           ├─ setBody(checkAndGetLicenseText) = 简化解码
    │           └─ return 改写后的字节码
    │
    └─ 其它类 → 原样返回

[运行阶段]
  用户粘贴激活码
    └─ 解码器 → 简化解码（跳过校验）+ 公钥替换（验签通过）
         └─ 无限用户、商业版、有效期至 2089-07-07
```

### 3.7 失败与降级行为

`transform()` 的两个 handler 都用 try/catch 包裹，失败时打印堆栈并抛出 `IllegalClassFormatException`（`KeyTransformer.java:65-67`、`141-144`）。按 `ClassFileTransformer` 的约定，**抛异常等价于返回 null，即该类按原始字节加载**，不会阻止类加载。因此：

| 条件 | 结果 |
|---|---|
| `ATLASSIAN_DIR` 未设置或路径不存在 | `handleLicenseDecoder` 抛 NPE → 解码器未被改写；旧版产品仍可只靠公钥替换通过，新版产品哈希校验会失败 |
| 目标版本没有 `verifyLicenseHash` 方法 | `NotFoundException` → 解码器未被改写；依赖公钥替换 |
| 目标版本 `checkAndGetLicenseText` 签名变化 | `setBody` 编译/查找失败 → 解码器未被改写 |
| `EncodedKeySpec` 在 premain 之前已被加载 | `addTransformer` 不是 retransform，公钥替换不生效 |
| JDK 9+ 模块化导致 Javassist 找不到 `java.*` 类 | `handleKeySpec` 失败 → 公钥替换不生效 |
| Atlassian 更换内置公钥 | `__h_ok` 不匹配 → 替换不发生，需更新 Agent 常量 |
| 产品版本升级后类名/方法名变化 | 对应改写失效，需适配 |
| 两个改写都成功 | 绝大多数版本可正常通过校验 |

另外，`transform()` 对非目标类始终返回原始 buffer，因此不会影响产品其它功能。

### 3.8 如何确认 Agent 生效

在目标产品的日志（如 `catalina.out`）中应能看到：

```text
the ATLASSIAN_DIR is：/opt/atlassian/confluence/confluence/WEB-INF/lib
============================== agent working ==============================
atlassian-agent: skip license hash check
atlassian-agent: skip verify the license.
```

- `the ATLASSIAN_DIR is：...`：解码器改写时打印（注意作者用了全角冒号）；
- `agent working`：公钥替换命中时打印；
- 后两条：解码器方法被调用时打印。

也可以用 `ps aux | grep java` 确认进程命令行里带有 `-javaagent:` 参数（README 第 73-75 行）。

---

## 4. 各产品差异

所有产品类都继承 `LicenseProperty`，差异集中在 `getProductName()` 和 `init()`/setter 覆写：

| KeyGen `-p` | 类 | 产品名前缀 | 特殊属性 |
|---|---|---|---|
| `conf` | `Confluence` | `conf` | — |
| `jira` | `JIRASoftware` | `jira.product.jira-software` | 写 `jira.*` + `greenhopper.*`；UNLIMITED edition |
| `jc` | `JIRACore` | `jira.product.jira-core` | `jira.*`；UNLIMITED edition |
| `jsd` | `JIRAServiceDesk` | `jira.product.jira-servicedesk` | `com.atlassian.servicedesk.*`；enterprise；numRoleCount=-1 |
| `bitbucket` | `Bitbucket` | **`stash`** | 历史产品名 |
| `bamboo` | `Bamboo` | `bamboo` | 不设用户数；Local Agent=-1、Remote Agent=1000、Plan=-1 |
| `fisheye` | `FishEye` | `fisheye` | — |
| `crucible` | `Crucible` | `crucible` | — |
| `crowd` | `Crowd` | `crowd` | — |
| `questions` | `Questions` | `com.atlassian.confluence.plugins.confluence-questions` | 插件：无 LicenseID、enterprise=true |
| `tc` | `TeamCalendars` | `team_calendars` | 插件 |
| `portfolio` | `Portfolio` | `com.radiantminds.roadmaps-jira` | 插件 |
| `training` | `Training` | `atlassian-jira-training` | 插件 + `Subscription=true` |
| `capture` | `Capture` | `bonfire` | 插件（`ThirdPlugin` 子类） |
| 其它任意值 | `ThirdPlugin` | 参数原值 | 第三方插件 key，如 `com.foo.bar`；`LicenseTypeName` 无前缀 |

---

## 5. 部署方式

### 5.1 通用步骤

1. 把 `atlassian-agent-jar-with-dependencies.jar` 放到服务器固定位置；
2. 在启动脚本或 `setenv.sh`/`setenv.bat` 中加入：
   ```bash
   export JAVA_OPTS="-javaagent:/path/to/atlassian-agent.jar ${JAVA_OPTS}"
   ```
3. 设置产品 lib 目录（本 fork 必需）：
   ```bash
   export ATLASSIAN_DIR="/opt/atlassian/confluence/confluence/WEB-INF/lib"
   # Bitbucket: /opt/atlassian/bitbucket/app/WEB-INF/lib
   ```
4. 重启产品；
5. 用 `java -jar atlassian-agent.jar -p ...` 生成激活码并在页面中激活。

### 5.2 Docker

README 第 99 行起给出了 Bitbucket / Confluence 的 Dockerfile 示例，核心是：

```dockerfile
COPY ./atlassian-agent-jar-with-dependencies.jar /opt/atlassian/
ENV ATLASSIAN_DIR="/opt/atlassian/confluence/confluence/WEB-INF/lib"
ENV JAVA_OPTS="-javaagent:/opt/atlassian/atlassian-agent-jar-with-dependencies.jar ${JAVA_OPTS}"
```

`ATLASSIAN_DIR` 必须在容器内指向产品实际 lib 目录，否则解码器改写会失败。

### 5.3 Windows

在产品的 `setenv.bat` 中设置 `JAVA_OPTS` 和 `ATLASSIAN_DIR`，注意路径分隔符与引号。Confluence Windows 部署另有注意事项（`doc/Confluence_FAQ.md`）。

---

## 6. 限制与风险

1. **强依赖 Java 8 时代的技术假设**
   - 直接改 `java.security.spec.EncodedKeySpec` 这个 JDK 类；
   - Javassist 3.21 对 Java 9+ 模块系统支持不完整；
   - 新版 Atlassian 产品可能使用更高的 JDK，Agent 可能部分或全部失效。

2. **环境变量是硬性依赖**
   - `ATLASSIAN_DIR` 必须正确，否则解码器改写失败；
   - 代码对 `null` 没有防御（`KeyTransformer.java:83-85`），错误配置只会得到 NPE 堆栈。

3. **版本适配成本**
   - `verifyLicenseHash` / `checkAndGetLicenseText` 的方法签名或类名一变，改写就失败；
   - Atlassian 更换内置公钥时 `__h_ok` 常量也必须更新。

4. **安全与合规风险**
   - 该 jar 会修改目标 JVM 的密码学相关类，属于高权限代码，不应在生产/受审计环境随意加载；
   - 私钥硬编码且公开，任何持有该 jar 的人都能签发被接受的 license；
   - 绕过商业软件授权存在法律与合规风险，请购买正版授权。

5. **实现瑕疵（不影响主流程）**
   - `ClassPool.getDefault()` 单例不断插入 classpath，且未 `detach()` `CtClass`；
   - `Can-Redefine-Classes: true` 并未实际使用；
   - 打印日志使用全角冒号 `：`，解析日志时需注意。

---

## 7. 附录：license 二进制格式

```text
Base64(                                    ┌─ 4 字节大端 int：text.length
    ┌──────────────────────────────────────┘
    │  [4B length][ 13 14 12 10 15 ][ zlib(license 明文) ][ DSA 签名 ]
    └─────────────────────────────────────────────────────────────────┘
) + "X02" + base31(Base64 载荷长度)
```

- 明文格式：`#<Date.toString()>\nKey=Value\nKey=Value...`；
- 压缩：`java.util.zip.Deflater`（zlib）；
- 签名：`SHA1withDSA`，1024 位 DSA 参数；
- 后缀：`X02` 为版本标识，后面的数字是 Base64 字符串长度（31 进制）。

**公钥/私钥对应关系**：

| 材料 | 位置 | 用途 |
|---|---|---|
| DSA 私钥（PKCS#8，Base64） | `Encoder.java:22` | KeyGen 签名 |
| 新公钥（X.509，Base64）`__h_nk` | `KeyTransformer.java:60` | 替换后用于验签 |
| 原厂公钥（X.509，Base64）`__h_ok` | `KeyTransformer.java:59` | 匹配目标，命中即替换 |

---

## 8. 附录：关键代码索引

| 功能 | 文件:行号 |
|---|---|
| KeyGen 入口 / 参数解析 | `Usage.java:50-77`、`60-66` |
| 产品分发 switch | `Usage.java:109-156` |
| license 属性初始化 | `LicenseProperty.java:37-61` |
| DataCenter 属性 | `LicenseProperty.java:127-135` |
| license 明文序列化 | `LicenseProperty.java:142-158` |
| 私钥常量 | `Encoder.java:22` |
| 压缩 + 前缀 + 签名 + 打包 | `Encoder.java:35-50`、`52-81` |
| Agent 入口 | `Agent.java:11-17` |
| 类加载分发 | `KeyTransformer.java:24-36` |
| 公钥替换（目标 A） | `KeyTransformer.java:38-68` |
| 解码器改写（目标 B） | `KeyTransformer.java:77-145` |
| `ATLASSIAN_DIR` 处理 | `KeyTransformer.java:82-94` |
| `verifyLicenseHash` 置空 | `KeyTransformer.java:123-125` |
| `checkAndGetLicenseText` 重写 | `KeyTransformer.java:126-139` |
| manifest 入口配置 | `pom.xml:44-55` |
