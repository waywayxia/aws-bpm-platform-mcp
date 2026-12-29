# 构建、安装与联调

## 1. 准备离线候选包

使用 JDK 17 运行 Gradle 8.5。`AWS63_LIB` 和 `AWS7_LIB` 分别指向经授权的 `bin/lib`。项目只编译引用平台库并在测试时加载它们。单版本可执行 `gradle :aws63:test :aws63:jar` 或 `gradle :aws7:test :aws7:jar`。

```sh
export AWS63_HOME=/path/to/awsinst63 AWS7_HOME=/path/to/awsinst7
export AWS63_LIB="$AWS63_HOME/bin/lib" AWS7_LIB="$AWS7_HOME/bin/lib"
gradle test jar
python3 scripts/package_app.py aws63
python3 scripts/package_app.py aws7
```

[组装脚本](../scripts/package_app.py)默认读取对应 `apps/install/com.awspaas.user.apps.tools.mcpserver`。也可用 `--source /path/to/reviewed-model-base` 指向经过审核的同版模型基包解压目录，根下应有 `repository` 和 `template`。若只有空平台，需要向原环境维护者获取这批模型。禁止拿另一个版本的模型凑齐文件。

[模型清单](../config/models.json)固定 BO、表单、模板、维护流程和配套数据窗口。脚本只取当前定义，生成独立 manifest，加入本次构建的 JAR。检查目标版本、字节码、XML、文件路径和 ZIP 完整性后输出 `dist/aws63/*.app` 或 `dist/aws7/1.0.5/*.app` 及 `.sha256`。模型正文保留原样，交付前人工核对模板脚本、数据范围和维护权限。没有导出数据库行、菜单授权、平台 SDK 或启动配置。若重新建模导致 ID 变化，需一起调整清单、对应模块 `config/McpProcesses.java` 和模型内部关联，再重新验证。

## 2. 在隔离测试环境安装

### macOS 本机 7.1GA 首次安装向导

准备好 `python/.venv` 和上面的候选包后，双击 [7平台首次安装.command](../7平台首次安装.command)。[向导源码](../python/examples/first_install_7.py)仅面向本机单节点 8088、标准目录结构。首次安装使用 1.0.5 候选包，已有 1.0.3 实例继续使用 `dist/aws7/` 中的旧包核验。新版本需要重新审查预期摘要与工具契约。只打开一个窗口，期间不要并行操作安装、卸载或发布。

1. 先核实终端中的实例目录。回车接受高亮值，直接打字替换，`0` 加回车退出或跳过当前操作。已登记时预选 `3` 使用该实例钥匙串，确认未登记时预选 `2`，登记状态不明时预选 `1` 单次登录。手工登录预填 `admin`，可直接改账号。密码始终由本人输入且不回显。选 `2` 后回车确认 `SAVE` 保存或更新登录，`0` 跳过保存。
2. 原生安装列表可读且应用目录不存在时，回车确认 `INSTALL` 上传并安装。待处理包相同则核对后续用，介质不同或实例变化时停止。已有应用默认只读核验。
3. 新装后检查应用文件、版本和管理员环境接口。如上次中断，双击 [7平台继续初始化.command](../7平台继续初始化.command)，该入口不上传、不重装。只有明确无发布版时才会提示 `SEED`。确认没有需要保留的配置后，回车同意首次发布对应版本工具集（构建 3 为 44 项，构建 4 和 5 为 50 项），`0` 跳过。提交前再次检查发布状态。已发布时只比对契约。不会创建业务账号或开启 SID 引导。
4. 本机 `dist/aws7/installer-status.json` 只记录最近阶段与包摘要。若中断，先看应用管理、待安装列表及发布记录。不要直接重复提交。向导不输出密码或 SID，上传沿用平台原生文件协议，服务端访问日志仍需脱敏。共享 Python 解释器可能读取已保存项，临时测试可选 `1`。

安装接口可能直接返回 `{"info":{}}`。向导单独识别安装回执，真实安装状态以文件、版本和管理员环境回读为准。响应不明只查询，不重发。若曾在“安装中”后看到“平台未确认操作”，先重开首次安装向导核验已安装状态，无需卸载。

### 原生控制台手工安装


1. 先核对平台版本、应用 ID 和包摘要。候选包的产品版本为 `1.0`，6.3GA 构建号为 `3`，7.1GA 候选构建号为 `4`。已有同 ID 应用时停止首次安装流程，按下方升级流程处理。不要覆盖包含业务试验模型的开发应用。
2. 通过平台应用管理上传对应 `.app`，检查依赖并安装，核对启动状态和 CMD 注册。先限制维护流程、数据窗口和工具定义访问范围，仅向获授权管理员开放。普通账号应无法从窗口直接维护或读取管理数据。未完成权限验收前不要对外开放。
3. 检查 `BO_EU_MCP_TOOL_RELEASE`（发布版）、`BO_EU_MCP_TOOL_DEFINITION`（工具定义）、`BO_EU_MCP_MODEL_PLAN`（建模计划）、`BO_EU_MCP_IDEMPOTENCY`（幂等记录）。检查大文本字段和流程绑定。6.3GA 共用一个维护流程，7.1GA 使用两个。核对运行状态和表单后再初始化。
4. 仅在确认没有已有发布数据的空环境，由平台管理员通过已认证的控制台 POST 调用 `com.awspaas.user.apps.tools.mcpserver_seed_modeling_tools`，参数为 `confirm=SEED_MODELING_TOOLS`。这是写操作。检查唯一已发布版本、定义数、校验和和大文本可读性。失败时先查平台结果，避免盲目重放。

## 3. 选择连接身份

| Profile | 范围 | 身份 |
|---|---|---|
| `inspect` | 固定本机 stdio，只读子集 | 6.3GA 普通引导，7.1GA 独立管理会话 |
| `business` | 启动、办理、查状态等业务操作 | 独立普通账号引导，POST CMD |
| `app-admin` | 7.1GA 应用管理 | 单独 stdio 进程，远程用 `--remote NAME` 指向预配置 HTTPS 目标 |
| `default` | 动态发布的工具 | 按目标平台授权配置，可能包含写入能力 |

`maintenance` 由维护脚本使用。普通业务进程不得混入管理凭据。客户端过滤不能替代服务端权限，普通身份应无法执行 `app.get`、修改工具或操作其他人的任务。

两版新代码默认关闭引导。需要启用时，由配置管理员在受控环境使用 `com.awspaas.user.apps.tools.mcpserver_configureSidBootstrap`，传入 `confirm=SET_SID_BOOTSTRAP`，明确设置 `uid` 为独立普通服务账号、`allowedIps` 为实际允许来源、`enabled=true`，`secret` 用至少 32 位的随机密钥。历史管理员引导配置不兼容。仅由本机密钥管理设施向对应客户端注入 `AWS_MCP_SID_BOOTSTRAP_SECRET`。不在仓库、命令行或日志中填写密钥。业务模式另设 `AWS_MCP_GATEWAY_URL` 和 `AWS_MCP_SID_TYPE=bootstrap`。

7.1GA 本机 macOS 可在 `python` 目录运行 `uv run --frozen python examples/keychain_7_admin.py`，核对目标后选 1 登记专用管理身份。其他系统可给独立管理进程注入 `AWS_MCP_ADMIN_SID`，或使用已配置的管理会话服务。参见 [profiles.py](../python/src/aws_dynamic_mcp/profiles.py)。

## 4. 只读验收与升级

使用本机 7.1GA 首装向导登记过钥匙串时，在 `python` 目录运行下面的命令。它通过[按实例核对的只读入口](../python/examples/inspect_installed_7.py)启动 stdio，使用当前安装目录对应的登记项，不回退到旧 `LOCAL`。需保留原始候选包。服务进程切换时重新启动检查。

```sh
.venv/bin/python examples/check_skill_bridge.py --version 7 --installer-keychain
```

本机 1.0.3 首装实测 44 项发布定义，`inspect` 可见 13 项工具另加网关状态，返回已安装、已启动、2 张表单。首次创建发布记录时 `checksum` 为空，现有实现跳过此项比对。向导核对工具契约和包摘要，不能据此认定发布记录已生成校验和。

如使用旧版维护钥匙串或 6.3GA 引导，在 `python` 目录只运行目标版本命令。7 的检查脚本专用 macOS 钥匙串，其他系统可用宿主 stdio 检查网关状态、工具清单和 `model_list`。可选 `--txguard` 仅在已装扩展时使用。

```sh
uv run --frozen python examples/check_skill_bridge.py --version 63
AWS_MCP_ADMIN_KEYCHAIN=1 uv run --frozen python examples/check_skill_bridge.py --version 7
```

检查工具只读注解、网关连接、表单数量与目标应用。另用测试账号验收拒绝路径和一条完整业务链，核对办理人、审批意见、流程终态和业务数据。离线测试不证明新包能安装或在线办理。

## 5. 本机 7.1GA 无交互升级

[升级脚本](../python/examples/upgrade_7.py)支持已在安装向导登记独立钥匙串的本机 macOS 8088 单节点实例。每次只处理 3→4 或 4→5，分步重新预检，不用于任意版本跳转。程序不打印会话、口令或原始服务端错误。需要同版旧包、新包和对应运行目录。请在仓库根目录执行。

```sh
python/.venv/bin/python -E -s python/examples/upgrade_7.py
python/.venv/bin/python -E -s python/examples/upgrade_7.py --apply
```

第一条仅读取，第二条供已获授权的 Agent 执行。执行时重新预检，通过后自动备份、上传、升级和同步，无需输入确认词。4→5 核验原 50 项和发布记录，不执行增量同步或全量初始化。新版首装及 4→5 仅做离线验证。已有 1.0.5 且 50 项契约一致时结束，不重复提交。其他构建、异常介质、非预期定义差异、运行实例变化或无法确认的写入均停止。不要在升级期间从其他入口并发操作。只锁定本机同一实例的该脚本进程。

- 只升级固定 MCP 应用。安装包超过 MCP 直接上传限制，Java 也禁止自升级，脚本使用平台原生应用管理上传与升级接口。核对 ZIP 和摘要，并检查 `manifest.xml` 中的 `installDate`。升级时平台把原安装时间写到此节点，打包时保留空节点。
- `dist/aws7/upgrades/<实例分组>/before-*/` 保存原安装包、安装目录副本、发布详情和工具定义。此快照**不包含数据库完整备份**。不要上传快照、访问日志或现场映射。正式环境需要独立的数据库及大文本备份。
- 升级后先检查版本、文件和管理接口，再比对原 44 项发布定义，预览只允许[指定的六项新增](business-7.md)，不接受自定义项变动、停用项和额外动作。仅当前 44 项仍与原快照一致且尚未发出增量同步时，可以在构建 4 补做同步。`sync-sent` 表示已经尝试写入，`verified.json` 记录确认结果。未知结果先回读。
- 若在升级差异文件时出现 `FileCompare.java:241`，核对两份清单和 `installDate`。先查实际构建与 JAR，再按应用状态恢复单个应用，并核实管理接口。不要因显示“完成启动”即判定所有 CMD 可用。保留失败介质，校验一致后移出待上传区，不自动删除其他介质。
- 已发布 50 项时，旧 JAR 无法处理新增动作。回退必须协调恢复应用和对应发布配置，不要只替换 JAR。此次实测覆盖了升级失败后原版文件恢复及单应用重启，未主动演练升级成功后回退数据库。

### 业务复验

[只读脚本](../python/examples/check_upgrade_business.py)使用已配置的本机普通业务引导和独立测试数据。`--scope` 指向不入库的 JSON，其中 `instance`、`process` 为实例和流程定义，`comments` 为办理账号与预期意见的映射，`views` 是 `{id, rows}` 数组，`id` 为子视图 ID，`rows` 为预期单号与金额字符串的映射。固定检查 `DOC_NO`、`AMOUNT` 和金额汇总。小范围样本应在一页内。通过密钥管理设施注入 `AWS_MCP_SID_BOOTSTRAP_SECRET`，不复用管理身份。

```sh
python/.venv/bin/python -E -s python/examples/check_upgrade_business.py --scope dist/aws7/upgrade-business-scope.json
```

### 其他升级场景

升级前备份原应用包、模型、配置 BO 和相关大文本存储，记录发布校验和。在同版克隆环境核对新增字段、构建号及自定义代码差异。7 可先用 [sync_7_tools.py](../python/examples/sync_7_tools.py) 预览定义差异，经审批再选择具体动作。6.3GA 逐项比对后走管理员维护。不要自动全量初始化已有环境。失败时停止新请求，按平台恢复流程还原原包和同一时间点数据，重新核对发布版、权限和业务回读。
