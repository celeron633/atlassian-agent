# atlassian-agent 编译与使用说明

> 更新日期:2026-12-10
> 适用版本:Jira Software 11.3.15 及同代 Atlassian 产品(兼容性分析见
> [Jira-11.3.15-compat-findings.md](Jira-11.3.15-compat-findings.md))

## 1. 编译方法

### 方式一:Maven(标准方式)

```bash
cd atlassian-agent
mvn clean package
# 产物:target/atlassian-agent-jar-with-dependencies.jar
```

> 版本号(帮助信息里显示的 `atlassian-agent version ...`)默认不写进 jar;
> 运行时 `Usage` 会回退到用 git 读取最新 commit 短哈希,拿不到则显示 `dev`。
> 要把版本号固化进 jar(CI 已自动传入),打包时加 `-Dgit.commit`:
> `mvn clean package -Dgit.commit=$(git rev-parse --short HEAD)`。

### 方式二:手动编译(本机无 Maven 时,已实测可用)

依赖清单(与 pom.xml 一致,从 Maven Central 下载):

| 依赖 | 版本 | 下载地址 |
|---|---|---|
| javassist | 3.21.0-GA | https://repo1.maven.org/maven2/org/javassist/javassist/3.21.0-GA/javassist-3.21.0-GA.jar |
| commons-cli | 1.4 | https://repo1.maven.org/maven2/commons-cli/commons-cli/1.4/commons-cli-1.4.jar |
| jaxb-api | 2.3.1 | https://repo1.maven.org/maven2/javax/xml/bind/jaxb-api/2.3.1/jaxb-api-2.3.1.jar |
| javax.activation | 1.2.0 | https://repo1.maven.org/maven2/com/sun/activation/javax.activation/1.2.0/javax.activation-1.2.0.jar |

Git Bash 下的完整构建脚本(2026-12-10 实测通过,注意 Windows 版 javac 需要
Windows 风格路径,Git Bash 里用 `cygpath -w` 转换;`REPO` 换成本地仓库路径):

```bash
REPO=/d/code/atlassian-agent   # 本地仓库路径,按需修改
BUILD=/tmp/aa-build
mkdir -p $BUILD/{libs,classes,fat}
cd $BUILD/libs

# 1. 下载依赖
for u in \
  org/javassist/javassist/3.21.0-GA/javassist-3.21.0-GA.jar \
  commons-cli/commons-cli/1.4/commons-cli-1.4.jar \
  javax/xml/bind/jaxb-api/2.3.1/jaxb-api-2.3.1.jar \
  com/sun/activation/javax.activation/1.2.0/javax.activation-1.2.0.jar; do
  curl -sO "https://repo1.maven.org/maven2/$u"
done

# 2. 编译(source/target 8,JDK 25 会有过时警告,可忽略)
find $REPO/src/main/java -name "*.java" \
  | cygpath -w | tr -d '\r' > $BUILD/sources-win.txt
LIBS=$(cygpath -w $BUILD/libs)
javac --release 8 -encoding UTF-8 \
  -cp "$LIBS\\javassist-3.21.0-GA.jar;$LIBS\\commons-cli-1.4.jar;$LIBS\\jaxb-api-2.3.1.jar;$LIBS\\javax.activation-1.2.0.jar" \
  -d "$(cygpath -w $BUILD/classes)" @$BUILD/sources-win.txt

# 3. 打 fat jar(解压依赖 + 合并 classes + manifest)
cd $BUILD/fat
for j in $BUILD/libs/*.jar; do unzip -oq "$j"; done
cp -r $BUILD/classes/* .
# 版本号 = 最新 commit 短哈希,写入 manifest(不在 git 仓库内时用 dev)
VER=$(git -C "$REPO" rev-parse --short HEAD 2>/dev/null || echo dev)
printf 'Manifest-Version: 1.0\nPremain-Class: io.zhile.crack.atlassian.agent.Agent\nMain-Class: io.zhile.crack.atlassian.Usage\nCan-Redefine-Classes: true\nImplementation-Version: %s\n\n' "$VER" > manifest.txt
jar cfm $BUILD/atlassian-agent-jar-with-dependencies.jar manifest.txt .
```

产物已放在 `D:\code\atlassian-agent\target\atlassian-agent-jar-with-dependencies.jar`。

> Javassist 3.21.0-GA 在 JDK 25(major 69)上实测可正常解析改写
> `java.security.spec.EncodedKeySpec`,无需升级版本。

Linux 原生环境下构建更简单(无需 cygpath,classpath 用 `:` 分隔):

```bash
REPO=/opt/atlassian-agent   # 本地仓库路径,按需修改
BUILD=/opt/atlassian-agent-build
mkdir -p $BUILD/{libs,classes,fat} && cd $BUILD/libs

for u in \
  org/javassist/javassist/3.21.0-GA/javassist-3.21.0-GA.jar \
  commons-cli/commons-cli/1.4/commons-cli-1.4.jar \
  javax/xml/bind/jaxb-api/2.3.1/jaxb-api-2.3.1.jar \
  com/sun/activation/javax.activation/1.2.0/javax.activation-1.2.0.jar; do
  curl -sO "https://repo1.maven.org/maven2/$u"
done

find $REPO/src/main/java -name "*.java" > $BUILD/sources.txt
javac --release 8 -encoding UTF-8 \
  -cp "$BUILD/libs/javassist-3.21.0-GA.jar:$BUILD/libs/commons-cli-1.4.jar:$BUILD/libs/jaxb-api-2.3.1.jar:$BUILD/libs/javax.activation-1.2.0.jar" \
  -d $BUILD/classes @$BUILD/sources.txt

cd $BUILD/fat
for j in $BUILD/libs/*.jar; do unzip -oq "$j"; done
cp -r $BUILD/classes/* .
VER=$(git -C "$REPO" rev-parse --short HEAD 2>/dev/null || echo dev)
printf 'Manifest-Version: 1.0\nPremain-Class: io.zhile.crack.atlassian.agent.Agent\nMain-Class: io.zhile.crack.atlassian.Usage\nCan-Redefine-Classes: true\nImplementation-Version: %s\n\n' "$VER" > manifest.txt
jar cfm "$REPO/atlassian-agent-jar-with-dependencies.jar" manifest.txt .
```

> 注:Linux 上 `--release 8` 在 JDK 21+ 同样只有过时警告;也可以直接去掉该
> 参数用默认版本(agent 只要求与运行 Jira 的 JVM 同版本或更低)。

### 运行单元测试

测试位于 `src/test/java`,覆盖关键流程:

| 测试类 | 覆盖内容 | 外部依赖 |
|---|---|---|
| `AtlassianDirResolutionTest` | ATLASSIAN_DIR 解析:环境变量优先、配置文件回退、注释/反斜杠处理 | 无(临时目录) |
| `AgentPremainTest` | premain 注册 KeyTransformer | 无 |
| `KeyTransformerTest` | hook 1(EncodedKeySpec 公钥替换字节码)+ hook 2(解码器校验绕过字节码;改写经 ClassLoader 验证,不依赖 ATLASSIAN_DIR);另含回归用例:重复/并发 transform 结果确定性(独立 ClassPool + detach)、异常 message 非 null、ATLASSIAN_DIR 指向不存在目录时报明确错误(子 JVM) | hook 2 相关用例用 `ATLASSIAN_DIR` 定位测试用 lib 目录,否则跳过;子 JVM 用例需 fat jar(见下) |
| `EncoderTest` | 许可证编码格式:base31 长度后缀、payload 往返(inflate 后与许可证文本一致) | 无 |
| `UsageTest` | CLI 回归:`-h`/`--help` 退出码 0(含带参数时优先)、缺必填参数退出码 1、完整生成流程退出码 0、selfPath 无 URL 转义、帮助输出带版本号(version() 任何情况下非空) | 子 JVM 跑 fat jar;需 fat jar(见下),否则跳过(version 非空用例除外) |
| `AgentE2ETest` | 端到端:子 JVM 挂 `-javaagent` 启动(**故意不设 ATLASSIAN_DIR**,回归 hook 2 走 ClassLoader 路径),验证公钥替换 + 默认/严格解码器都能解码生成的许可证 | 需 `ATLASSIAN_DIR` 指向真实 lib(仅用于构造子 JVM classpath);agent jar 从测试类加载来源定位(或 `-Datlassian.agent.jar=<jar>`) |

标准方式(Maven,junit 4.13.2 已在 pom 中声明):

```bash
mvn test  # 直接跑;23 个测试执行,3 个(hook 2 顺序 + hook 2 并发 / e2e)因未设 ATLASSIAN_DIR 被跳过
```

2026-12-10 起 hook 2 本身不再依赖 `ATLASSIAN_DIR`(优先经 ClassLoader 定位类),
但测试仍用它定位真实的 extras lib 目录;想跑全 26 个测试:

```bash
ATLASSIAN_DIR='D:\...\atlassian-jira\WEB-INF\lib' mvn test -Datlassian.agent.jar=$PWD/target/atlassian-agent-jar-with-dependencies.jar   # Windows
ATLASSIAN_DIR=/opt/.../WEB-INF/lib mvn test -Datlassian.agent.jar=$PWD/target/atlassian-agent-jar-with-dependencies.jar                    # Linux
```

未设 `ATLASSIAN_DIR` 时相关测试通过 JUnit `Assume` 自动跳过,不会失败。

手动编译环境下(无 Maven),另下 junit-4.13.2.jar 和 hamcrest-core-1.3.jar 后:

```bash
BUILD=/tmp/aa-build   # 沿用上面的构建目录
mkdir -p $BUILD/testlibs && cd $BUILD/testlibs
curl -sO https://repo1.maven.org/maven2/junit/junit/4.13.2/junit-4.13.2.jar
curl -sO https://repo1.maven.org/maven2/org/hamcrest/hamcrest-core/1.3/hamcrest-core-1.3.jar

cd /tmp/aa-build
find /d/code/atlassian-agent/src/test/java -name "*.java" \
  | cygpath -w | tr -d '\r' > testsources-win.txt
mkdir -p testclasses
javac --release 8 -encoding UTF-8 \
  -cp "$BUILD\\atlassian-agent-jar-with-dependencies.jar;$BUILD\\testlibs\\junit-4.13.2.jar" \
  -d "$(cygpath -w $BUILD/testclasses)" @$BUILD/testsources-win.txt

ATLASSIAN_DIR='D:\...\atlassian-jira\WEB-INF\lib' java \
  -cp "$BUILD\\atlassian-agent-jar-with-dependencies.jar;$BUILD\\testclasses;$BUILD\\testlibs\\junit-4.13.2.jar;$BUILD\\testlibs\\hamcrest-core-1.3.jar" \
  org.junit.runner.JUnitCore \
  io.zhile.crack.atlassian.agent.AtlassianDirResolutionTest \
  io.zhile.crack.atlassian.agent.AgentPremainTest \
  io.zhile.crack.atlassian.agent.KeyTransformerTest \
  io.zhile.crack.atlassian.keygen.EncoderTest \
  io.zhile.crack.atlassian.agent.AgentE2ETest \
  io.zhile.crack.atlassian.UsageTest
```

> e2e 测试要求测试类由 **fat jar** 加载(这样 `KeyTransformer` 的 code source
> 是 jar 文件),上面手动命令把 fat jar 放在 classpath 首位即满足;UsageTest 的
> 子 JVM 用例同理(或加 `-Datlassian.agent.jar=<fat jar>`);2026-12-11
> 在 JDK 25 + Jira 11.3.15 实测 26 个测试全部通过。

## 2. 程序参数(KeyGen)

同一个 jar 既作 `-javaagent` 挂载,也作独立程序生成激活码。参数:

| 参数 | 必填 | 说明 |
|---|---|---|
| `-p` / `--product` | 是 | 产品名,见下表 |
| `-s` / `--serverid` | 是 | Jira 的 Server ID(见下文获取方法) |
| `-m` / `--mail` | 是 | 邮箱(任意有效格式即可) |
| `-o` / `--organisation` | 是 | 组织名(任意) |
| `-n` / `--name` | 否 | 联系人姓名,默认取邮箱 |
| `-d` / `--datacenter` | 否 | 生成 Data Center 许可(默认 false) |
| `-h` / `--help` | 否 | 打印帮助 |

`-p` 支持的取值:

| 值 | 产品 |
|---|---|
| `jira` | JIRA Software(通用 jira) |
| `jc` | JIRA Core |
| `jsd` | JIRA Service Desk |
| `conf` | Confluence |
| `questions` | Confluence Questions 插件 |
| `tc` | Team Calendars 插件 |
| `bamboo` | Bamboo |
| `bitbucket` | Bitbucket |
| `fisheye` / `crucible` | FishEye / Crucible |
| `crowd` | Crowd |
| `portfolio` / `training` / `capture` | 对应 Jira 插件 |
| `*` | 第三方插件,格式如 `com.foo.bar` |

## 3. 基本使用步骤(Jira 11.3.15 standalone 为例)

### 3.1 获取 Server ID

以管理员登录 Jira 后,进入 设置(齿轮图标)→ System → **Licensing** 区块
(Jira 11 的 `system-admin-sections.xml` 中确认存在该区块),许可证详情页会显示
本机 Server ID,格式类似 `AAAA-BBBB-CCCC-DDDD`(README 中也有提示)。

### 3.2 配置 agent(Windows)

编辑 `atlassian-jira-software-11.3.15-standalone\bin\setenv.bat`,加入:

```bat
set JAVA_OPTS=-javaagent:D:\code\atlassian-agent\target\atlassian-agent-jar-with-dependencies.jar %JAVA_OPTS%
```

**2026-12-10 起 `ATLASSIAN_DIR` 不再是必需的**:hook 2 优先用 JVM 传给
`transform()` 的 ClassLoader 定位 `Version2LicenseDecoder`,与安装目录无关。
仅当 ClassLoader 路径解析失败时才回退到 `ATLASSIAN_DIR`(环境变量或
配置文件,见下),此时它必须指向 `WEB-INF\lib`。旧版 agent jar 则**必须**设置
(README 只给了 confluence/bitbucket 的路径示例,Jira 同理)。

### 3.2.1 用配置文件代替环境变量(可选,仅兜底路径需要)

新版 agent 正常情况不需要 ATLASSIAN_DIR。只有兜底路径生效时(ClassLoader
定位失败)才需要配置;不想改 setenv 的话,可以在 **agent jar 同目录**放一个
`atlassian-agent.properties`:

```properties
# D:\code\atlassian-agent\target\atlassian-agent.properties
ATLASSIAN_DIR=D:\atlassian-jira-software-11.3.15-standalone\atlassian-jira\WEB-INF\lib
```

- 单行 `key=value`,支持 `#` / `!` 注释;**Windows 路径的反斜杠原样书写**,
  不需要转义(配置文件是手工解析的,不走 `Properties.load` 的转义规则);
- **优先级:环境变量 `ATLASSIAN_DIR` > 配置文件**。环境变量存在且非空时
  直接使用,配置文件被忽略;
- 生效时日志会打印来源:`atlassian-agent: ATLASSIAN_DIR from <文件路径> = <值>`;
- 两者都没设置时,报清晰的 `IllegalClassFormatException: ATLASSIAN_DIR not set: ...`
  (不再是旧版的 NPE)。

Linux/macOS 的配置见 [第 4 节](#4-linux-部署)。

### 3.3 启动并确认 agent 生效

```bat
bin\start-jira.bat
```

在控制台/日志中应看到:

```
============================== agent working ==============================
atlassian-agent: skip verify the license.
atlassian-agent: skip license hash check        (严格解码器路径,可能出现)
```

### 3.4 生成激活码

```bat
java -jar D:\code\atlassian-agent\target\atlassian-agent-jar-with-dependencies.jar -p jira -s <ServerID> -m admin@example.com -o test
```

输出中 `Your license code` 之后的那一大段字符串即激活码(不要复制提示行)。

### 3.5 激活

Jira 管理后台 → System → Licensing(或首次启动的许可证页面)粘贴激活码。
Data Center 许可加 `-d` 参数。

## 4. Linux 部署

以 Jira Software 11.3.15 standalone 的 `.tar.gz` 发行版为例。

### 4.1 前置条件

- **JDK 21 或更高**(Jira 11 的类是 major 65/Java 21 字节码,JDK 17 及以下
  无法运行;可用 `bin/check-java.sh` 自检)。设置 `JAVA_HOME` 指向该 JDK。
- 建议用专用非 root 用户运行(如 `jira`)。

### 4.2 安装目录结构

```bash
sudo mkdir -p /opt/atlassian
sudo tar -zxf atlassian-jira-software-11.3.15-standalone.tar.gz -C /opt/atlassian
# 安装目录:/opt/atlassian/atlassian-jira-software-11.3.15-standalone
# Jira Home (数据目录):默认 ~/atlassian-jira-home,可在 bin/setenv.sh 里
# 设置 JIRA_HOME 覆盖;日志在其 logs/ 下
sudo chown -R jira:jira /opt/atlassian/atlassian-jira-software-11.3.15-standalone
```

### 4.3 部署 agent jar 并配置 setenv.sh

把 `atlassian-agent-jar-with-dependencies.jar` 放到固定位置(如
`/opt/atlassian-agent/`),然后编辑安装目录下的 `bin/setenv.sh`,加入:

```bash
export JAVA_OPTS="-javaagent:/opt/atlassian-agent/atlassian-agent-jar-with-dependencies.jar $JAVA_OPTS"
```

要点:

- 2026-12-10 起新版 agent **不需要** `ATLASSIAN_DIR`:hook 2 优先经 JVM 传入的
  ClassLoader 定位类,环境变量只是兜底(见 [3.2](#32-配置-agentwindows));
- 旧版 agent jar 则必须设 `ATLASSIAN_DIR`,且必须指向**安装目录**下的
  `atlassian-jira/WEB-INF/lib`(agent 从这里取 extras jar 做类解析),不是 Jira Home。
  注意:环境变量只被从该 shell 启动的进程继承,改完要确认运行中 JVM 实际环境
  (`cat /proc/<pid>/environ`),见 [Jira-11.3.15-compat-findings.md §9](./Jira-11.3.15-compat-findings.md);
- `setenv.sh` 由 `start-jira.sh` 自动 source,放其他位置无效;
- `-javaagent` 放在 `$JAVA_OPTS` 前面即可,Jira 自己的参数会追加在后。

如果用的是旧版 agent,也可以不设环境变量,改为在 jar 同目录放
`atlassian-agent.properties`(见 [3.2.1](#321-用配置文件代替环境变量仅兜底路径需要)),
环境变量优先于文件。

### 4.4 启动与验证

```bash
cd /opt/atlassian/atlassian-jira-software-11.3.15-standalone/bin
./start-jira.sh            # 前台启动,Ctrl+C 停止
# 后台:/opt/atlassian/.../bin/start-jira.sh &  或 nohup
```

默认 HTTP 端口 **8080**(已核实 `conf/server.xml`:Connector 8080、AJP 8009),
首次访问 `http://<主机>:8080` 走安装向导。验证 agent 生效:

```bash
grep "agent working" ~/atlassian-jira-home/logs/atlassian-jira.log
# 应看到 "===== agent working =====" 及激活时的 "skip verify the license"
```

### 4.5 生成激活码并激活

```bash
java -jar /opt/atlassian-agent/atlassian-agent-jar-with-dependencies.jar \
  -p jira -s <ServerID> -m admin@example.com -o myorg
```

Server ID 在 Web 界面 设置 → System → Licensing 中查看;激活码粘贴到该页面。

### 4.6 可选:systemd 托管

```ini
# /etc/systemd/system/jira.service
[Unit]
Description=Jira Software
After=network.target

[Service]
Type=forking
User=jira
Environment=JAVA_HOME=/opt/jdk-21
WorkingDirectory=/opt/atlassian/atlassian-jira-software-11.3.15-standalone/bin
ExecStart=/opt/atlassian/atlassian-jira-software-11.3.15-standalone/bin/start-jira.sh
ExecStop=/opt/atlassian/atlassian-jira-software-11.3.15-standalone/bin/stop-jira.sh
Restart=on-failure

[Install]
WantedBy=multi-user.target
```

> systemd 环境下 `JAVA_OPTS`/`ATLASSIAN_DIR` 仍写在 `bin/setenv.sh` 里即可,
> 无需在 unit 文件中重复定义。

## 5. 常见问题

- **日志没有 "agent working"**:`JAVA_OPTS` 未生效(Windows 确认 start-jira.bat /
  Linux 确认 start-jira.sh source 了你编辑的 setenv 文件),或 jar 路径错误。
  注意 agent 的输出走 `System.out`,Linux standalone 下会进**安装目录**的
  `logs/catalina.out`,不在 `JIRA_HOME/log/atlassian-jira.log` 里。
- **启动报 IllegalClassFormatException**:新版 agent 仅在 ClassLoader 定位失败
  **且** `ATLASSIAN_DIR` 环境变量和 `atlassian-agent.properties` 都没设置时才报
  此错(带明确提示);或兜底路径生效时路径不对(目录不存在时 `listFiles()`
  返回 null 也会失败)。
- **激活成功但页面显示 "not legitimate" 横幅(forged license)**:说明 hook 1 生效
  而 hook 2 没生效。新版 agent(2026-12-10 起)走 ClassLoader 路径,基本不会再
  出现;若用的是旧版 jar,最常见原因是运行中 JVM 的 `ATLASSIAN_DIR` 指向错误
  目录(如升级 Jira 后仍指向旧版本安装)。用 `cat /proc/<pid>/environ` 确认 JVM
  实际看到的环境(环境变量只被从该 shell 启动的进程继承),改成当前版本的
  `WEB-INF/lib` 路径后重启。完整案例分析见
  `Jira-11.3.15-compat-findings.md` §9。
- 各产品 FAQ 见 `doc/` 下 `JIRA_FAQ.md`、`Confluence_FAQ.md` 等。