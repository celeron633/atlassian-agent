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

1. `ATLASSIAN_DIR`(**2026-12-10 起可选**,见 §9.6):旧版 agent 必须指向
   `D:\atlassian-jira-software-11.3.15-standalone\atlassian-jira\WEB-INF\lib`
   (README 只写了 confluence/bitbucket 的路径)。
   **2026-12-10 起支持配置文件**:`KeyTransformer.resolveAtlassianDir()` 先读
   环境变量 `ATLASSIAN_DIR`(优先),未设置时回退读 agent jar 同目录的
   `atlassian-agent.properties`(手工解析 `key=value`,反斜杠原样,不走
   `Properties.load` 转义)。两者都没设时抛带提示的 `IllegalClassFormatException`
   (旧行为是 `Objects.requireNonNull(libs.listFiles())` NPE)。三种场景均已实测:
   仅文件、环境变量覆盖文件、两者皆无。同日 hook 2 改为优先经 ClassLoader
   定位类,ATLASSIAN_DIR 降级为兜底(§9.6)。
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
- [x] 待办:实际启动 Jira 并用 keygen 激活 —— 已完成(2026-12-10,Debian 主机)。
      激活成功但页面出现 "forged license" 横幅,原因已定位并解决,见 §9。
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

## 9. 实战排查:激活成功但页面显示 "not legitimate" 横幅(2026-12-10)

### 9.1 症状

在 Debian 主机(用户 `jira`)上以 `-javaagent` 挂载 agent 启动 Jira 11.3.15 后:

- 激活流程**能通过**(许可证被接受并保存);
- 但页面顶部出现横幅:**"The product license you're using is not legitimate.
  Contact your license issuer"**。

### 9.2 横幅的触发链路(反编译确认)

```
LicenseForgedCondition.shouldDisplay = !LegitimacyLicenseCheck.isPass()
  └─ LegitimacyLicenseCheckImpl:遍历 licenseManager.getLicenses() 的每一条许可证
      └─ CachingForgedLicenseDetectorImpl.isLicenseForged:
          只 catch LicenseVerificationException → 命中即 forged=true
          └─ 用的是严格解码器 new Version2LicenseDecoder(true, true)
              (FullJiraConfiguration$JiraCoreConfiguration 第 5142 行装配)
              └─ verifyLicenseHash=true → doDecode 调 verifyLicenseHash(Properties)
                  → keygen 许可证没有 hash 字段 → 抛 LicenseVerificationException
```

关键事实(均在 atlassian-extras-3.4.6.jar / WEB-INF/classes 反编译中确认):

- `LicenseVerificationException` 的**唯一抛出点**在 `verifyLicenseHash` 内部;
- 激活路径(`LicenseDecoder.parseNewLicense`)用的是**无参构造**
  `new Version2LicenseDecoder()`(第 2678 行装配),`verifyLicenseHash=false`,
  只做签名校验 —— 签名校验被 hook 1(公钥替换)绕过,所以**激活能过**;
- 存储的许可证字符串是**原样保存**的(`DefaultLicenseDetails` 直接存原始字符串,
  `LicenseStringFactoryImpl`/`LicensePair` 的重新封装是遗留代码,且 `packLicense`
  产出的也是同一种 X02+base31 格式),不存在"存储时被改写"的干扰;
- 全部 lib jar 中只有 `atlassian-extras-3.4.6.jar` 引用 `Version2LicenseDecoder`。

因此「激活成功 + 横幅」这个组合精确等价于:**hook 1 生效、hook 2 未生效**。
hook 1(`EncodedKeySpec` 公钥替换)不依赖 ATLASSIAN_DIR;hook 2 需要 ATLASSIAN_DIR
定位 `Version2LicenseDecoder`,解析失败时抛 `IllegalClassFormatException`,该类以
未修改的字节码加载。

### 9.3 排查过程

1. 从症状反推:激活过 = hook 1 在工作;横幅 = 严格解码器抛了
   `LicenseVerificationException` = `verifyLicenseHash` 没被清空 = hook 2 没生效。
2. 排除其他假设:确认存储字符串为原样(无重封装)、异常抛出点唯一、lib 中类引用唯一。
3. Windows 本机检查:无 `atlassian-agent.properties`、`setenv.bat` 未改动。
4. 关键一步 —— 在 Debian 上直接看**运行中 JVM 进程**的环境变量:
   ```bash
   cat /proc/$(pgrep -f Bootstrap)/environ | tr '\0' '\n' | grep ATLASSIAN_DIR
   ```
   结果:
   ```
   ATLASSIAN_DIR=/home/jira/atlassian-jira-software-8.20.30-standalone/atlassian-jira/WEB-INF/lib
   ```
   **指向的是旧的 8.20.30 安装目录**,而实际运行的是 11.3.15。

### 9.4 根因

环境变量设置过期:升级 Jira 到 11.3.15 后,`ATLASSIAN_DIR` 仍指向旧的
`8.20.30` 的 `WEB-INF/lib`。hook 2 据此解析类时拿到的是旧版 extras 的类
(解析失败或把 11.3.15 的类替换成旧字节码),11.3.15 的严格解码器未被正确 patch。

附带教训:**环境变量只被从该 shell 启动的进程继承**。在交互 shell 里 `export`
后用 `env` 看到的是 shell 自己的环境;Jira 若由 systemd/服务/其他会话启动,
必须查 `/proc/<pid>/environ` 才能确认 JVM 实际看到的环境。

### 9.5 解决

- 把 `ATLASSIAN_DIR` 改为 11.3.15 的路径并重启 Jira(横幅检测
  `CachingForgedLicenseDetectorImpl` 有缓存,必须重启进程):
  ```
  ATLASSIAN_DIR=/home/jira/atlassian-jira-software-11.3.15-standalone/atlassian-jira/WEB-INF/lib
  ```
  同时更新当初设置该变量的地方(`.bashrc`/`.profile`/setenv 脚本)。
- 验证:应出现 `========= agent working =========`、
  `the ATLASSIAN_DIR is:...`(路径应为 11.3.15)、
  `atlassian-agent: skip verify the license.`、`skip license hash check`;横幅消失。
- **注意日志位置**:agent 的这些输出全是 `System.out.println`,不走 log4j。
  Linux standalone 下 JVM 的 stdout 重定向到**安装目录**下的
  `logs/catalina.out`(本例:`/home/jira/atlassian-jira-software-11.3.15-standalone/logs/catalina.out`),
  而**不在** `JIRA_HOME/log/atlassian-jira.log` 里——在后者 grep 会一无所获。
  2026-12-10 实测:修正环境变量并重启后,catalina.out 中依次出现
  `agent working` → `the ATLASSIAN_DIR is:...11.3.15...` →
  `skip verify the license.` ×3 → `skip license hash check` ×1,两个 hook 均生效。

### 9.6 根治方案:hook 2 不再依赖 ATLASSIAN_DIR(已采用,2026-12-10)

§9.4 的根因是配置错误而非代码缺陷,但"升级 Jira 后忘了改 ATLASSIAN_DIR"这类
问题可以根治。同日按要求重新应用了 loader 方案:

- `transform()` 优先用传入的 ClassLoader 定位类
  (`cp.appendClassPath(new LoaderClassPath(loader))`),彻底不依赖 ATLASSIAN_DIR;
  原 ATLASSIAN_DIR 方式降级为兜底(仅 ClassLoader 路径解析失败时使用,
  此时日志才打印 `the ATLASSIAN_DIR is:...`);
- e2e 测试同步改为子 JVM **故意不设 ATLASSIAN_DIR**,回归无环境变量场景;
- 测试:16 个用例全部通过(Windows 手动构建 16/16;WSL `mvn test` 16 跑通,
  未设 ATLASSIAN_DIR 时按预期跳过 2 个 Assume 用例)。

部署新版 jar 后,`ATLASSIAN_DIR` 环境变量可以整体移除。