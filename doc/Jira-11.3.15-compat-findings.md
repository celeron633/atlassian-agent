# atlassian-agent 对 Jira Software 11.3.15 的兼容性分析

> 分析日期:2026-12-10
> 目标版本:D:\atlassian-jira-software-11.3.15-standalone(Jira Software 11.3.15, standalone 发行版)
> 分析方法:jar 内容比对 + jadx 1.5.7 反编译 + 全量 jar 扫描(引用追踪)

## 结论(先行)

**已实测通过:agent 无需修改任何代码,即可用于 Jira Software 11.3.15。**

2026-12-10 在本机(Temurin JDK 25.0.4.1)完成端到端验证:手动编译打包 agent 后,
以 `-javaagent` 挂载,用 Jira 11 真实的 `atlassian-extras-3.4.6.jar` 解码器生成并解码
keygen 产出的 Jira Software 许可证:

- Hook 1(`EncodedKeySpec([B)V` 公钥替换):**生效** —— 打印
  `========= agent working =========`,公钥确实被替换为 keygen 对应公钥(比对 true);
- Hook 2(默认 `new Version2LicenseDecoder()`):**解码成功**,返回 26 个属性;
- 严格模式 `new Version2LicenseDecoder(true, true)`(即伪造许可证检测用的实例):
  **解码成功**,打印 `skip verify the license` + `skip license hash check`。

之前担心的 Javassist 3.21.0-GA(2017)风险**未出现**:它能正常解析并改写
JDK 25(major 69)的 `java.security.spec.EncodedKeySpec` 字节码,pom 无需升级。

## 1. 打包结构变化(不影响 hook,hook 按类名匹配)

老版本 Jira 的 `atlassian-extras-decoder-v2.jar` 已不存在,拆分为 4 个 jar(均在
`atlassian-jira/WEB-INF/lib/` 下):

| jar | 内容 |
|---|---|
| atlassian-extras-3.4.6.jar | 含 `com/atlassian/extras/decoder/v2/Version2LicenseDecoder.class`(hook 目标类) |
| atlassian-extras-api-3.4.6.jar | API 接口 |
| atlassian-extras-common-3.4.6.jar | `LicenseException` 等公共类 |
| atlassian-extras-key-manager-3.4.6.jar | `KeyManager`、`PublicKeys`、`SortedProperties` |

`KeyTransformer` 按**类全名**匹配(`com/atlassian/extras/decoder/v2/Version2LicenseDecoder`),
与 jar 名无关 → 不受拆分影响。
`handleLicenseDecoder` 需要的导入类(`LicenseException`、`KeyManager`、`SortedProperties`、
`org.apache.commons.codec.binary.Base64`)全部仍存在,commons-codec-1.19.0.jar 也在 lib 中。

## 2. Version2LicenseDecoder:javap + jadx 反编译确认

新版类(jadx 反编译自 atlassian-extras-3.4.6.jar)关键结构:

```java
private volatile boolean verifyLicenseHash;          // 新增字段(旧版没有)
private volatile boolean skipVerificationBeforeCutoffDate;

public Properties doDecode(String licenseString) {
    String encoded = getLicenseContent(removeWhiteSpaces(licenseString));
    byte[] zipped = checkAndGetLicenseText(encoded);   // ← agent 替换此方法体,绕过签名校验
    Properties props = loadLicenseConfiguration(unzipText(zipped));
    if (this.verifyLicenseHash) {
        verifyLicenseHash(props);                      // ← agent 清空此方法体,绕过哈希校验
    }
    return props;
}

private byte[] checkAndGetLicenseText(String)         // 存在,签名与旧版一致($1 = String)
private void verifyLicenseHash(Properties)            // 存在(方法)
```

agent 的 `KeyTransformer` 用 `getDeclaredMethod("verifyLicenseHash")` 按名字取方法 ——
新版虽然多了同名字段,但 Javassist 的 getDeclaredMethod 只找方法,仍能命中
`verifyLicenseHash(Properties)`;替换后的空方法体与之兼容。
`checkAndGetLicenseText(String)` 的替换体(读长度→读文本→跳过 KeyManager.verify→返回)
与新版 doDecode 的调用方式完全兼容。

## 3. Jira 11 新增的"伪造许可证检测"——已被覆盖

Jira 11 在 `WEB-INF/classes/com/atlassian/jira/license/` 下新增了:

- `ForgedLicenseDetector` / `CachingForgedLicenseDetectorImpl`:调用
  `licenseDecoder.decode(licenseString)`,若抛 `LicenseVerificationException` 则判定为伪造;
- `LegitimacyLicenseCheckImpl`:对所有许可证做上述检测。

Spring 装配(`FullJiraConfiguration$JiraCoreConfiguration`,反编译确认):

```java
// 第 5142 行:伪造检测用的解码器
new CachingForgedLicenseDetectorImpl(cacheManager, new Version2LicenseDecoder(true, true));
// 第 2678 行:主解码路径
return new Version2LicenseDecoder();
```

两处都是同一个被 hook 的类:
- `verifyLicenseHash=true` 时 doDecode 会调用 `verifyLicenseHash(Properties)` → 方法体已被 agent 清空;
- `checkAndGetLicenseText` 的签名校验(KeyManager.verify)→ 方法体已被 agent 替换。

→ **伪造检测同样被绕过,无需额外处理。**

## 4. 主许可证解码路径确认未变

`LicenseDetailsFactoryImpl$JiraProductLicenseManager`(反编译确认):

```java
this.licenseDecoder = new DelegatingLicenseDecoder(
    ImmutableList.of(new Version2LicenseDecoder(), new Version1LicenseDecoder()));
this.licenseManager = new DefaultLicenseManager(this.licenseDecoder, defaultAtlassianLicenseFactory);
```

仍然走 extras 的 `DefaultLicenseManager` → `Version2LicenseDecoder`,hook 生效。

属性名兼容性:
- `Product` 命名空间映射未变:`"jira"` → `Product.JIRA`(keygen 的
  `jira.product.jira-software.*` 前缀仍可识别);
- `JiraProductLicenseFactory` / `DefaultJiraLicense` 读取的属性
  (`active`、`LicenseEdition`、`LicenseTypeName`、`NumberOfUsers` 等)与 keygen
  (`JIRASoftware`/`LicenseProperty`)生成的属性一致;
- keygen 的封装格式(`X02` + base31 长度、5 字节前缀 13,14,12,10,15、deflate)与新版
  `canDecode`/`unzipText` 的解析逻辑一致。

## 5. 公钥 hook(EncodedKeySpec)确认仍然有效

`atlassian-extras-key-manager-3.4.6.jar` 中 `PublicKeys.LICENSE_STRING_KEY_V2` 的 base64
与 agent 代码中 `__h_ok` **逐字节一致**;`KeyManager.generatePublicKey` 通过
`X509EncodedKeySpec`(继承自 `EncodedKeySpec`)构造公钥,agent 对
`EncodedKeySpec([B)V` 构造器的 hook 依然能把它替换成 keygen 对应的公钥 `__h_nk`。

## 6. 使用注意(Jira 场景)

1. `ATLASSIAN_DIR` 必须指向:
   `D:\atlassian-jira-software-11.3.15-standalone\atlassian-jira\WEB-INF\lib`
   README 只写了 confluence/bitbucket 的路径。
   **2026-12-10 起支持配置文件**:`KeyTransformer.resolveAtlassianDir()` 先读
   环境变量 `ATLASSIAN_DIR`(优先),未设置时回退读 agent jar 同目录的
   `atlassian-agent.properties`(手工解析 `key=value`,反斜杠原样,不走
   `Properties.load` 转义)。两者都没设时抛带提示的 `IllegalClassFormatException`
   (旧行为是 `Objects.requireNonNull(libs.listFiles())` NPE)。三种场景均已实测:
   仅文件、环境变量覆盖文件、两者皆无。
2. Windows 下在 `bin\setenv.bat` 中设置(本机已构建好的 jar 在
   `D:\code\atlassian-agent\target\atlassian-agent-jar-with-dependencies.jar`):
   ```
   set JAVA_OPTS=-javaagent:D:\code\atlassian-agent\target\atlassian-agent-jar-with-dependencies.jar %JAVA_OPTS%
   set ATLASSIAN_DIR=D:\atlassian-jira-software-11.3.15-standalone\atlassian-jira\WEB-INF\lib
   ```
3. 验证:启动日志中应出现 `========= agent working =========` 与
   `atlassian-agent: skip license hash check` / `skip verify the license`。
4. 生成激活码(本机无 Maven,已用 javac 手动编译;或直接运行上面的 jar):
   ```
   java -jar D:\code\atlassian-agent\target\atlassian-agent-jar-with-dependencies.jar ^
     -p jira -s <ServerID> -m <email> -o <organisation>
   ```
   ServerID 可在 Jira 的 "My Applications" 页面找到;激活时粘贴生成的 license code。

## 7. 环境确认与验证记录(2026-12-10)

- [x] **JDK 版本**:Jira 11.3.15 的类文件为 major 65(Java 21 字节码,经
      `JiraLicenseManagerImpl.class` 头部 `ca fe ba be 00 00 00 41` 确认);
      BUILDING.txt 仅写 "17 or later"。本机为 Temurin OpenJDK 25.0.4.1(major 69),
      无 Maven、无 ~/.m2、发行版不自带 JRE。
- [x] **Javassist 版本风险排除**:3.21.0-GA 在 JDK 25 上成功解析并改写
      `java.security.spec.EncodedKeySpec`(major 69),无需升级 pom。
- [x] **importPackage 引用的类全部存在**:`DefaultPropertiesPersister`、
      `AbstractLicenseDecoder`、`LicenseVerificationException`、`LicenseException`、
      `KeyManager`、`SortedProperties` 均在 3.4.6 系列 jar 中(部分类在
      extras-3.4.6 与 extras-common-3.4.6 中重复,无影响)。
- [x] **端到端实测通过**(见"结论"):两个 hook、默认/严格两种解码器实例全部正常。
      另经 javap 确认 `KeyManager.generatePublicKey` 使用
      `X509EncodedKeySpec([B)V`,该类在 JDK 25 中继承 `EncodedKeySpec`,hook 路径成立。
- [ ] 待办:实际启动 Jira 并用 keygen 激活(配置 setenv.bat → start-jira.bat →
      检查日志中的 agent 标记 → 页面激活),确认无 "forged license" 告警。
- [ ] `JiraLicenseManagerImpl` / `MultiLicenseStore` / `LicenseStringFactory` 尚未逐一
      反编译确认,但解码入口已确认收敛到 `Version2LicenseDecoder`,且实测已通过。

## 8. 构建方式备忘(本机无 Maven)

```bash
# 依赖 jar 下载自 repo1.maven.org(与 pom.xml 一致)
javac --release 8 -encoding UTF-8 -cp <deps> -d classes @sources.txt
# 解压依赖 jar + 合并 classes + 写 manifest(Premain-Class/Main-Class/Can-Redefine-Classes)
jar cfm atlassian-agent-jar-with-dependencies.jar manifest.txt .
```

产物已复制到 `D:\code\atlassian-agent\target\atlassian-agent-jar-with-dependencies.jar`。