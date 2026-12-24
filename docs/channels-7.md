# 7.1GA 本机建模和普通办理

适用于 macOS、单节点 8088 和已核对的 MCP 应用 1.0.4。以下命令从一体包根目录运行。先对照[环境检查](../START.md)，确认实例与用户授权，再按[宿主配置示例](../config/stdio.example.toml)替换路径并选择需要的进程。`--modeling` 和 `--business` 是[本机连接程序](../python/examples/instance_7.py)的参数，原有 `aws-dynamic-mcp --profile business` 仍使用独立普通引导。

| 连接 | 身份 | 标准构建 4 的范围，不含网关状态 |
|---|---|---|
| `bpm7_inspect` | 安装向导登记的本实例管理身份 | 13 项只读工具 |
| `bpm7_modeling` | 同一实例专用管理员登记，独立进程 | 14 项模型、版本、字典和表单工具，可写入 |
| `bpm7_submitter` / `bpm7_reviewer` | 两个独立的普通门户账号 | 每个 15 项业务工具，实际操作还受任务与字段权限约束 |

## 建模

```sh
python/.venv/bin/python -E -s python/examples/check_instance_7.py --modeling
```

检查程序只读取工具声明和配置表单数量。正式连接使用 `instance_7.py --modeling`。先读取应用内模型，再按授权执行 `model_plan → model_validate → model_apply`。不要将这条进程配置到不可信的宿主。它使用管理身份，未提供应用部署、组织管理、启动授权或任务办理工具。管理员凭据不会传给业务进程。

## 登记和切换业务身份

双击 [7平台业务账号.command](../7平台业务账号.command)，选 1，输入本人有权使用的普通门户账号与口令。首次默认别名 `submitter`。v0.1.3 在 `submitter` 已存在且 `reviewer` 缺失时预选 `reviewer`，已有登记必须输入 `UPDATE` 才允许覆盖。登记使用平台门户登录，核对本人用户标识、管理员专用接口明确拒绝以及待办工具存在后，才允许确认保存。别名只允许小写英文开头的字母、数字、下划线或短横线。不同应用实例、别名和管理员登记相互隔离。共享 Python 解释器的其他程序可能有读取权限，请只在可信设备登记。

```sh
python/.venv/bin/python -E -s python/examples/check_instance_7.py --business submitter
python/.venv/bin/python -E -s python/examples/check_instance_7.py --business reviewer
```

正式连接按别名启动两个进程。填报时使用 `bpm7_submitter`，复核时转到 `bpm7_reviewer`，先用 `list_my_tasks` 核对目标实例和办理权限，再按[业务工具说明](business-7.md)操作。每条连接固定一个办理身份，不传 `asUser`，不修改平台全局 SID 引导配置。不在参数、日志或仓库中保存密码与会话。已登记的口令保存在系统钥匙串，登录时由平台发放会话，正常关闭时尝试退出本进程登录。只读请求过期可尝试一次重新登录，写入超时或过期先核对结果，禁止重放。

更新前先关闭原进程，选 1 重新登记。删除选 2，核对别名后输入 `DELETE`，只删除本机对应保存项。删除登记不会自动让已经签发的会话失效。遇到验证码、多因素、密码过期、强制改密或权限判断不明确时，使用原生门户完成必要操作。登录失败不改用其他账号。脚本不设置或重置用户密码。


## 双人验收登记（v0.1.3）

打开 [7平台双人登记.command](../7平台双人登记.command)，在本人终端指定两个不同的普通账号。可由本机启动器用 `--submitter` 和 `--reviewer` 预填账号，密码仅在独立终端输入。先核对 `reviewer`，再核对 `submitter`。已匹配的条目不会改写。若复核员别名已绑定其他身份，先通过单人入口核对。只有复核员登记已验证后，才允许交互确认调整填报员的错误绑定。每次保存后重新登录核对身份。中途退出不会撤回已确认的登记。全程不涉及流程或模型写入。

`check_instance_7.py --business submitter` 成功只能证明该别名能连接，不能单靠别名判断实际参与者。对具体测试流程，先读 `check_start_permission` 中的 `uid` 与分工比对，再查本人待办。身份不符时暂停建单。此前发行的 v0.1.2 未含本节双人入口。


## 按实际待办选择角色

[路由脚本](../python/examples/route_7.py)支持本机 7.1GA 单节点。只读核对，不能发起、认领或提交。每次只检查一个明确的流程版本和实例。`bpm7_<别名>` 是约定连接名，不证明宿主已注册该连接。

1. 将[配置模板](../config/roles-7.example.json)复制到个人目录 `~/.local/share/aws-bpm-platform/roles-7.json` 或指定 `--config`。文件仅本人可读写，不要放在源码或解压包里。`instances` 下可配置多套轮流占用 8088 的实例，键取 `doctor_7.py` 的 `instance`。只匹配当前实例。仅记录预期普通账号、别名、业务角色和模型映射，不放口令、SID 或引导密钥。禁止把多个别名映射到同一账号。
2. `flows` 的键是本地业务名称，`processDefId` 取实际版本，`starter` 指向预期发起人。`nodes` 用 `describe_process` 返回的人工节点 `id` 映射到允许的别名数组。节点标题和角色标签仅供阅读。新版本上线后重新核对 ID。每流程最多 20 个业务别名。登记多个身份可以用单人向导或上方双人向导。
3. 在运行包根目录运行下面的命令。清单只检查本流程涉及的别名登记元数据，不会枚举整台电脑的钥匙串。后两条会分别启动独立普通身份的 stdio 连接，检查本人实际用户及流程权限。工具返回的实例和任务 ID 仅在当前测试上下文使用。

```sh
python/.venv/bin/python -E -s python/examples/route_7.py --flow expense --inventory
python/.venv/bin/python -E -s python/examples/route_7.py --flow expense --start
python/.venv/bin/python -E -s python/examples/route_7.py --flow expense --instance <流程实例ID>
```

| 状态 | 处理 |
|---|---|
| `INVENTORY` | 展示选定流程的角色、连接名、登记状态和已配置实例数，不代表已登录。 |
| `START_READY` | 所有预期身份已核对，指定发起人拥有该版本启动权限。是否发起由本次业务授权决定。 |
| `MATCHED` | 只有一个活动任务，唯一办理人本人待办、实际身份、流程及节点均匹配。返回别名、连接名、节点 ID 和任务 ID。 |
| `MULTIPLE_TASKS` | 多个活动任务，逐项列出候选人，不自动选第一位。会签按授权范围逐项办理，每次都重新核对。 |
| `CLAIM_REVIEW`、`WAITING_OR_SPECIAL_TASK`、`WAITING` | 认领、等待、特殊状态单独核对，不执行完成任务。 |
| `ENDED` | 已结束，另查 `controlState` 和意见，不直接推断为正常办结。 |
| `ENROLL_REQUIRED` | 仅为缺失别名登记，不能借用管理员或替换其他身份。 |
| `IDENTITY_MISMATCH`、`ROLE_MISMATCH`、`UNMAPPED_NODE` | 核对实际账号、别名和版本节点。不要根据标题猜测。 |
| `NO_MATCHING_INBOX`、`AMBIGUOUS_TASK`、`TASKS_CHANGED`、其他检查错误 | 停止选择，刷新待办及状态；空待办不代表流程结束。 |

匹配结果是短时快照。脚本退出即关闭自己启动的连接。Agent 使用对应连接时必须再次核对本人 UID、待办、节点及任务 ID，特别是业务身份刚更新或待办发生转移时。发起人需有目标实例的读取权限。单账号读取最多 20 页。路由只覆盖登记过的普通身份，不代替服务端授权或集群并发控制。


### 引擎有活动项但没有人工待办

7.1GA 总分总实测中，父流程的信号捕获任务计入 `activeTaskCount`，却没有出现在普通账号的 `tasks`。当前源码在实例未结束、无异常、所有映射身份均查不到待办且可见任务为空时，复读状态。稳定时返回 `WAITING` 和 `engineTaskCount`、`visibleTaskCount`。没有推荐账号，不调用提交。状态变化、结束时仍有活动项、可见人工任务与引擎数量不一致时仍停止并返回 `TASKS_CHANGED`。`WAITING` 本身不能判定具体等待原因；需要时由获授权的只读诊断入口核对订阅名与关联范围。已发布 v0.1.3 对该情形仍会返回 `TASKS_CHANGED`。
