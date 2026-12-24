# 7.1GA 业务应用交付脚手架

[交付入口](../python/examples/delivery_7.py)与[工程模板](../delivery/templates/README.md.in)随 v0.1.4 一体包提供。适用于已装 MCP 1.0.4 的 macOS 8088 单节点开发实例。无需修改平台应用、安装 DevOps 或重启平台。CLI 调用原有 50 项工具中的应用、建模和业务动作，开发小组及安全组清单使用两个固定的原生管理查询命令。没有新增服务端动作。

## 前置条件

- 先按 [START](../START.md) 准备 Python 环境，核对 `doctor_7.py --live`，使用安装向导登记的同实例管理员和[两名普通门户办理人](channels-7.md)。在本机 `roles-7.json` 的 `accounts` 下配置 `submitter`、`reviewer` 和预期 UID。示例配置只含占位值。独立项目不需要借用其他流程映射。
- 构建需要已安装的 Gradle 8.5、实例 `jdk17` 与 `bin/lib`。可通过 `--gradle` 传入本机 Gradle 可执行文件绝对路径。脚本不下载厂商依赖，不远程执行命令。只对自己创建、已审核的 Gradle 项目执行构建。
- 仅用于新建测试应用，应用 ID 为 `com.awspaas.user.apps.` 加一个小写字母开头的英文数字段。拒绝接管已有项目。未提供通用存量模型迁移、复杂网关自动生成、跨实例回滚或持久补偿。

## 从空目录到验收

在运行包根目录打开 Bash。以下 ID 和标题为示例，替换为本次唯一应用。`init` 要求目标目录尚不存在。`groups` 只返回当前有效开发小组和指定分类的启用安全组清单，不输出成员、权限矩阵或登录数据。

```bash
set -eu
app=com.awspaas.user.apps.deliverydemo7
project="$HOME/Projects/$app"
delivery7() {
  python/.venv/bin/python -E -s python/examples/delivery_7.py "$@" --project "$project" --app "$app"
}
delivery7 groups --category ''
delivery7 groups --category 用户
delivery7 init --name 办公用品申领
```

先核对 `delivery.json` 和生成的 Java 源码。以下操作需明确的应用、权限和测试写入授权。脚本不弹出额外确认。开发组只有一个时可省略 `--team`，多个时必须提供目标 ID。安全组按完整分类和名称匹配，不能取列表第一项。示例的普通用户组会授予**该组全部成员**这个新流程的启动权。需要更小范围时先准备专用测试组。

```bash
delivery7 create --apply
delivery7 models --apply
delivery7 audit
delivery7 build --gradle /path/to/gradle
delivery7 deploy --apply
delivery7 grant --category 用户 --group 普通用户 --apply
delivery7 exercise --apply
python3 "$project/verify.py" --runtime "$PWD"
```

`inspect --app <应用ID>` 可独立只读盘点 BO、表单、流程、视图数量，不需要本地项目。其他操作按 `--project` 定位工程。`verify` 与生成的 `verify.py` 执行相同的只读检查。`exercise` 会真实创建并办理一张测试单，提交两条意见。已有本次实例时只沿该实例继续核对，不另起一单。默认单据 `TEST-001`、金额 `123.45`，只在专用空台账上执行。更改业务字段、节点拓扑或多单场景时需要相应的验收逻辑，不能直接复用双节点断言。

## 绑定与保护范围

- 工程内 `event`、`controller`、`job`、`atform`、`service` 平级。应用插件类置于根包。局部节点事件 `SubmissionEvent` 挂在申报节点 `TASK_AFTER_COMPLETE`，只在配置的流程定义下写回 `DELIVERY_RECEIPT`。确认回执等于当前实例 ID，才能进入复核验收。
- 每个模型按清单顺序执行 `model.plan → model.validate → model.apply → model.discover`。`${bo.name}` 使用 BO 实际名称，`${form.id}` 和 `${process.id}` 取实际保存 ID，`${reviewer.uid}` 取对应业务别名。不能把临时 UUID 当作保存结果。模型集合建完后再取摘要，避免表单保存规范化 BO 导致误判。可用完整值占位符引用已保存的其他模型。默认支持本应用的简单串行模板，事件类限本应用 `event` 包。
- 构建前核对实际 ID、模型摘要、节点与事件；将 `*.id` 和 `*.uid` 生成到 `src/main/resources/delivery.properties`，校验 JAR 内的资源和事件类。工程、包和备份含现场映射，仅本机保留。不要在源码中保存密码、SID 或引导配置。
- 部署仅针对当前工程，核对已装应用名称、版本、当前构建、现场 JAR、待处理介质及新包摘要。只组装当前 BO、表单、流程、视图、模板和业务 JAR。保留 `installDate`，只增加构建号。含其他第三方 JAR、自定义 Web 文件等非模板资产时会停止。最大上传 700 KiB。平台原生升级后回读运行状态、JAR 和模型基线。JAR 未变时不重复升级。
- `.delivery/<实例标识>/state.json` 保存应用来源、模型映射、最后计划、构建、验收实例及待确认步骤。每次写入前记录 `pending`。发生超时、应用变动或异常时，先运行 `audit`，按计划、模型、应用、业务键或待办回查真实状态；不自动清除 `pending`，不要盲目重放。锁仅作用于同一工程目录。`build-N/before` 是升级前安装目录副本，不包含数据库。涉及回退时同步核对模型、授权和已有单据。不要直接删除现场应用。

## 本机验证

独立空应用已验证创建、四模型回读、事件部署、启动授权、双人办理、正式审批记录、金额合计及重复验收。另以三部门预算应用验证只读盘点。`verify.py` 验证平台与网关返回，不覆盖真实浏览器页面交互。
