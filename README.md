# AWS BPM Platform MCP

[建模与普通业务连接](docs/channels-7.md)说明本机安装向导钥匙串、建模通道及普通账号的独立登记和切换。本版 Java 1.0.5 提供[存量模型变更保护](docs/delivery-7.md)。旧计划需重建，原摘要基线须人工核对。新版首装及 4→5 升级尚待独立实例验证。另见[双人登记](7平台双人登记.command)和[按实际待办选择角色](docs/channels-7.md#按实际待办选择角色)。

炎黄盈动 AWS 6.3GA 与 7.1GA 的 MCP 运行组件。配套 [Skill 仓库](https://github.com/waywayxia/aws-bpm-platform-skill) 提供建模约定、版本选择与验收步骤。宿主通过 stdio 调用 Python，Python 从平台的 Java 应用读取已发布工具，再通过 CMD 请求执行。

**7.1GA 已在本机单节点完成终端首装及只读联调，6.3GA 仍待独立安装验证。** 两版共用应用 ID `com.awspaas.user.apps.tools.mcpserver`，只在隔离测试平台验证安装。从 [v0.1.19 公开发行页](https://github.com/waywayxia/aws-bpm-platform-mcp/releases/tag/v0.1.19) 下载 macOS 一体包后先读 [START.md](START.md)。使用其中预编译的 7.1GA 应用无需 SDK。自行从源代码组装时需另备授权 SDK 和同版 MCP 模型基包。

| 平台 | Java 模块 | 字节码 | 工具定义 | 默认本机地址 |
|---|---|---|---|---|
| 6.3GA | [aws63](https://github.com/waywayxia/aws-bpm-platform-mcp/tree/v0.1.19/java/aws63/src) | Java 8 | [34 项](contracts/aws63.json) | `http://127.0.0.1:8088/portal` |
| 7.1GA | [aws7](https://github.com/waywayxia/aws-bpm-platform-mcp/tree/v0.1.19/java/aws7/src) | Java 17 | [50 项已验证](contracts/aws7.json)，[44 项已验证基线](contracts/aws7-1.0.3.json) | `http://127.0.0.1:8088` |

## 7.1GA 本机首次安装

可匿名下载 [macOS 一体包](https://github.com/waywayxia/aws-bpm-platform-mcp/releases/download/v0.1.19/aws-bpm-platform-mcp-7.1ga-macos-v0.1.19.zip)。GitHub 自动生成的 Source code 不含安装介质。连接平台需要自己的授权环境和账号。

在 macOS 上按[部署说明](docs/setup.md)准备 Python 环境和已核对的安装包，再打开[首次安装向导](7平台首次安装.command)。安装后中断可使用[继续初始化](7平台继续初始化.command)。向导登记的钥匙串按实例目录隔离，复查使用 `--installer-keychain`。实测从 44 项升级至 50 项并通过契约核验，日常只读入口按权限过滤。

## 已有部署时接入

使用 Python 3.11+ 和 uv。在仓库根目录执行以下离线逻辑测试，首次安装依赖需要访问包源。

```sh
cd python
uv sync --locked
uv run --frozen python -m unittest discover -s tests
uv run --frozen aws-dynamic-mcp --help
cd ..
python3 scripts/check_skill.py /path/to/aws-bpm-platform-skill
```

按[接入与安装说明](docs/setup.md)准备账号，选用 [stdio 示例](config/stdio.example.toml)中的一组配置。Agent 先核对 `aws_gateway_status` 和 `tools/list`，再按本次授权执行。工具清单只描述发布基线，实际可见范围取决于平台发布记录、身份和客户端配置。

1.0.4 的[任务表单、子表和数据视图](docs/business-7.md)提供六项新增工具。从 1.0.3 升级可由 Agent 使用[无交互升级脚本](python/examples/upgrade_7.py)，参见[版本检查、快照与恢复](docs/setup.md#5-本机-71ga-无交互升级)。本机实测 44 项原定义保持一致，升级后 50 项，六项新增动作已通过普通业务 stdio 验证。

## 修改及交付

1. 选择对应的 Java 模块。业务权限和参数校验放在服务端，通用传输及客户端过滤在 [Python](python/src/aws_dynamic_mcp)。
2. 变更工具时，同步对应版本 `contracts` 与 Skill 的 `references/*/tools.json`。运行 Gradle `test` 对照 Java 定义，再用 [check_skill.py](scripts/check_skill.py) 比较两个仓库。检查范围包括工具名、动作、必填项、完整输入输出声明及四项操作注解。Java 测试在模块 build/tool-schemas.json 生成基线，变更时先审查差异，再同步 [6.3GA](contracts/aws63-schemas.json)、[7.1GA](contracts/aws7-schemas.json) 与 Skill 的分版 schemas.json。对象型输出未列明的字段仍需业务回读验证。
3. 按[构建与回退步骤](docs/setup.md)重新组装候选包，记录两仓提交号、平台版本、包摘要和实际验收结果。源码不提交 SDK、安装包、凭据、业务实例、日志和备份。发布前审核应用包、网关和历史差异，公开附件只包含允许分发的内容。

6.3GA 的附件示例需要单独建立样例表单和流程。7.1GA 的 TxGuard 规则和异常查询依赖增强应用，部分诊断还需要观测组件。当前包未包含这些扩展，也未包含现场试验用的事件、控制器及业务模型。

## 可选示例

[独立应用模板和演练](docs/delivery-7.md)仅用于开发环境。示例的 Java 事件、业务工程和单独启动的巡检或补偿服务均按需使用。只读查询、建模与普通办理可独立运行。
