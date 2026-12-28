# 7.1GA 本机运行包 · v0.1.14

[单计划受控补偿](docs/delivery-7.md#单计划受控补偿)独立启动，默认只提供预览，执行前复查原订阅和子单。

[预算归集只读 MCP](docs/delivery-7.md#归集任务只读-mcp)按父实例、幂等键或状态查归集记录，单独绑定已部署的持久预算工程。

[业务应用交付脚手架](docs/delivery-7.md)提供单表、主子表、采购金额分级、动态派单、主管审批、合同会签、年度预算与持久归集模板，可独立生成 Gradle 工程、解析实际模型 ID、校验局部事件、部署新应用和复验测试单。仅在受控开发实例中使用。

[建模与普通业务连接](docs/channels-7.md)说明本机安装向导钥匙串、建模通道及普通账号的独立登记和切换。本版 Java 应用仍为 1.0.4，无需重复升级。新增[双人登记](7平台双人登记.command)和[按实际待办选择角色](docs/channels-7.md#按实际待办选择角色)。

适用于 macOS 上的 7.1GA 单节点测试实例，端口 8088。Java 应用 1.0.4，Python 网关 0.1.14，配套 Skill v0.3.13。需要可用的 Python 3.11+ 和 uv。首次同步需要依赖源或完整的本地缓存。使用预编译应用无需 Gradle 或 SDK。保留整个解压目录，尤其是两个版本的 `.app` 文件。

## 从这里开始

在解压目录运行以下命令。第一条会创建本地隔离环境，第二条只检查文件和实例，不登录平台。

```sh
(cd python && uv sync --locked)
python/.venv/bin/python -E -s python/examples/doctor_7.py
```

| 结果 | 下一步 |
|---|---|
| `INSTALL_AVAILABLE` | 核实确为目标空实例后打开 `7平台首次安装.command`，用户在终端完成登录和登记。 |
| `FILES_ONLY` | 已登记且获准联调时运行下方 `--live`，核对已发布工具和本机 stdio。 |
| `CHECK_KEYCHAIN` | 由用户在首次安装向导选 2 登记当前实例。已有应用不会重复安装。 |
| `CHECK_RELEASE_HISTORY` | 核对历史配置，只有确认首次发布时才打开 `7平台继续初始化.command`。 |
| `UPGRADE_AVAILABLE` | 已授权本机升级时，由 Agent 按[升级说明](docs/setup.md#5-本机-71ga-无交互升级)运行 `upgrade_7.py --apply`。 |
| `CHECK_UPGRADE_SNAPSHOT` | 已装构建 4，仍是旧版清单。检查升级前快照和预览差异，不能直接全量发布。 |
| `READY` | 本机独立只读进程验证通过。按[示例](config/stdio.example.toml)接入宿主，再查当前连接。 |
| 其他 `CHECK_*` | 检查端口、实例、包、待处理介质或工具差异。未确认之前不写入、不自动重放。 |

```sh
python/.venv/bin/python -E -s python/examples/doctor_7.py --live
```

`--live` 仅对已核对的本机实例使用对应钥匙串进行登录、读取和 stdio 检查。退出码 0 对应 `FILES_ONLY` 或 `READY`，其余状态为 2。应用管理、业务办理和普通用户授权仍需分别验证。工具参数见[业务说明](docs/business-7.md)。

构建 3 的旧包用于既有安装核验和升级前备份。首次安装默认选构建 4。升级后不能仅换回旧 JAR，须配套恢复发布定义。正式环境另备份数据库和大文本存储。本包不含测试单据、账号、SDK、第三方增强应用或运行日志。
