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

双击 [7平台业务账号.command](../7平台业务账号.command)，选 1，输入本人有权使用的普通门户账号与口令。首次默认别名 `submitter`。本地修订版在 `submitter` 已存在且 `reviewer` 缺失时预选 `reviewer`，已有登记必须输入 `UPDATE` 才允许覆盖。登记使用平台门户登录，核对本人用户标识、管理员专用接口明确拒绝以及待办工具存在后，才允许确认保存。别名只允许小写英文开头的字母、数字、下划线或短横线。不同应用实例、别名和管理员登记相互隔离。共享 Python 解释器的其他程序可能有读取权限，请只在可信设备登记。

```sh
python/.venv/bin/python -E -s python/examples/check_instance_7.py --business submitter
python/.venv/bin/python -E -s python/examples/check_instance_7.py --business reviewer
```

正式连接按别名启动两个进程。填报时使用 `bpm7_submitter`，复核时转到 `bpm7_reviewer`，先用 `list_my_tasks` 核对目标实例和办理权限，再按[业务工具说明](business-7.md)操作。每条连接固定一个办理身份，不传 `asUser`，不修改平台全局 SID 引导配置。不在参数、日志或仓库中保存密码与会话。已登记的口令保存在系统钥匙串，登录时由平台发放会话，正常关闭时尝试退出本进程登录。只读请求过期可尝试一次重新登录，写入超时或过期先核对结果，禁止重放。

更新前先关闭原进程，选 1 重新登记。删除选 2，核对别名后输入 `DELETE`，只删除本机对应保存项。删除登记不会自动让已经签发的会话失效。遇到验证码、多因素、密码过期、强制改密或权限判断不明确时，使用原生门户完成必要操作。登录失败不改用其他账号。脚本不设置或重置用户密码。


## 双人验收登记（本地修订版）

打开 [7平台双人登记.command](../7平台双人登记.command)，在本人终端指定两个不同的普通账号。可由本机启动器用 `--submitter` 和 `--reviewer` 预填账号，密码仅在独立终端输入。先核对 `reviewer`，再核对 `submitter`。已匹配的条目不会改写。若复核员别名已绑定其他身份，先通过单人入口核对。只有复核员登记已验证后，才允许交互确认调整填报员的错误绑定。每次保存后重新登录核对身份。中途退出不会撤回已确认的登记。全程不涉及流程或模型写入。

`check_instance_7.py --business submitter` 成功只能证明该别名能连接，不能单靠别名判断实际参与者。对具体测试流程，先读 `check_start_permission` 中的 `uid` 与分工比对，再查本人待办。身份不符时暂停建单。此前发行的 v0.1.2 未含本节双人入口。
