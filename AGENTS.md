# AGENTS.md

面向 AI 编码代理的项目说明。人类用户请先看 README.md。

## 项目是什么

pengzhile/atlassian-agent 的本地 fork:一个 `-javaagent` 形式的 Atlassian 产品
许可证 agent + 独立运行的 keygen。同一个 fat jar 两用:

- `-javaagent` 挂载:通过 Javassist 字节码改写实现公钥替换与校验绕过;
- `java -jar` 运行:生成激活码(入口 `io.zhile.crack.atlassian.Usage`)。

本机部署目标:Jira Software 11.3.15 standalone,
安装在 `D:\atlassian-jira-software-11.3.15-standalone`。

## 代码结构

```
src/main/java/io/zhile/crack/atlassian/
├── Usage.java                 # keygen 入口(Main-Class)
├── agent/
│   ├── Agent.java             # premain 入口,注册 KeyTransformer
│   └── KeyTransformer.java    # 两个 hook + ATLASSIAN_DIR 解析(核心文件)
├── keygen/Encoder.java        # 许可证编码(deflate + DSA 签名 + base64 + X02 + base31 长度后缀)
├── license/                   # LicenseProperty 基类 + products/ 下各产品子类
└── utils/Base64.java
src/test/java/                 # JUnit 4 测试(见"测试")
doc/                           # 中文文档:构建、使用、Jira 11 兼容性分析、各产品 FAQ
```

## 两个 hook 的机制(KeyTransformer)

1. **hook 1 — 公钥替换**:改写 `java.security.spec.EncodedKeySpec([B)V` 构造器,
   在字段 `__h_ok`(原公钥字节)赋值时换成 `__h_nk`(agent 私配公钥)。JDK 21+ 的
   `X509EncodedKeySpec` 继承自 `EncodedKeySpec`,所以覆盖全部公钥加载路径。
2. **hook 2 — 校验绕过**:改写 `com.atlassian.extras.decoder.v2.Version2LicenseDecoder`,
   `checkAndGetLicenseText(String)` 跳过 KeyManager.verify、`verifyLicenseHash(Properties)`
   清空,并打印 "skip verify the license" / "skip license hash check"。
   目标类优先通过 `transform()` 传入的 ClassLoader 定位
   (`cp.appendClassPath(new LoaderClassPath(loader))`),**不依赖 ATLASSIAN_DIR**;
   仅当 ClassLoader 路径解析失败时才回退到 ATLASSIAN_DIR 指向的 lib 目录。

Jira 11 不需要额外适配(PR #6 的 KeyManager.reset() 方案针对旧版快照;现有 hook 已
实测覆盖 Jira 11,见 `doc/Jira-11.3.15-compat-findings.md`)。

## ATLASSIAN_DIR 解析规则(可选兜底)

2026-12-10 起 ATLASSIAN_DIR **不再是必需的**:hook 2 首选经 ClassLoader 定位类,
只有兜底路径生效时才用到。兜底路径的解析优先级:**环境变量 > agent jar 同目录的
`atlassian-agent.properties` 配置文件 > 报错**(`IllegalClassFormatException`,
信息明确)。配置文件手工解析 key=value(不走 `Properties.load`——它会把 Windows
路径的 `\` 当转义符),支持 `#`/`!` 注释。核心逻辑在
`KeyTransformer.resolveAtlassianDir(String, File)`(包级静态方法,可直接单测)。

## 构建

- **标准方式**:`mvn clean package`(本机无 Maven 时用下面的手动方式)。
- **手动方式**:Git Bash + `javac --release 8` + 手工 fat jar,完整脚本(含依赖
  下载地址、cygpath 注意事项、Linux 版本)见 `doc/build-and-usage.md` §1。
  依赖:javassist 3.21.0-GA、commons-cli 1.4、jaxb-api 2.3.1、javax.activation 1.2.0。
  fat jar 产物:`target/atlassian-agent-jar-with-dependencies.jar`。
- manifest 必须含:`Premain-Class: io.zhile.crack.atlassian.agent.Agent`、
  `Main-Class: io.zhile.crack.atlassian.Usage`、`Can-Redefine-Classes: true`;
  建议再带 `Implementation-Version: <最新 commit 短哈希>`(版本号,手动构建脚本
  与 CI 都会写入;`Usage` 运行时读取并随帮助打印,读不到时回退 git、兜底 `dev`)。

## 测试

JUnit 4.13.2(pom 已声明 test scope)。运行方式(Maven 或手动 JUnitCore)、各测试
类覆盖范围见 `doc/build-and-usage.md` §1「运行单元测试」。

- 6 个测试类共 26 个用例,覆盖:ATLASSIAN_DIR 解析、premain 注册、两个 hook 的
  字节码改写、hook 并发/重复 transform 的确定性回归、异常 message 非 null、
  Usage CLI 退出码/帮助/版本号、许可证编码格式往返、子 JVM `-javaagent` 端到端解码。
- hook 2(顺序 + 并发)/ e2e 测试仍用 `ATLASSIAN_DIR` 定位真实 lib 目录(仅测试用):
  设了才运行,未设时通过 `Assume` 自动跳过(26 个用例跑 23 个、跳过 3 个,不算失败;
  JUnitCore 的 "OK (N tests)" 把跳过的也计入 N)。
  e2e 的子 JVM 故意不设 ATLASSIAN_DIR,回归 hook 2 走 ClassLoader 路径。
- e2e 测试要求测试类由 fat jar 加载(靠 code source 定位 agent jar),或用
  `-Datlassian.agent.jar=<jar>` 指定;UsageTest 的子 JVM CLI 用例同理
  (目录型 code source 下经 `Assume` 跳过)。

## 环境注意事项(Windows + Git Bash)

- Windows 版 javac/java 需要 Windows 风格路径;Git Bash 里用 `cygpath -w` 转换。
  管道喂给 cygpath 要写 `| xargs cygpath -w`(裸管道会报 usage 错误),并
  `tr -d '\r'` 去掉回车。
- `printf` 会把 `\a` 等解释成转义;写含反斜杠的文件(如测试用 properties)
  用编辑工具直接写,别用 printf。
- Git Bash 的 `/tmp` 映射到 `C:\Users\<user>\AppData\Local\Temp`。
- 本机 JDK 25 可正常跑 javassist 3.21.0-GA 与全部测试。

## 提交约定

- **Conventional Commits**:`feat:` / `fix:` / `docs:` / `test:` 等前缀,
  描述用中文。
- 用户要求提交时才提交;推送需另行确认。