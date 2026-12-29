# 7.1GA 业务应用交付脚手架

[交付入口](../python/examples/delivery_7.py)与[工程模板](../delivery/templates/README.md.in)随 v0.1.18 一体包提供。适用于已装 MCP 1.0.4 的 macOS 8088 单节点开发实例。无需修改平台应用、安装 DevOps 或重启平台。CLI 调用原有 50 项工具中的应用、组织、建模和业务动作，开发小组及安全组清单使用两个固定的原生管理查询命令。持久预算的只读诊断由预算应用单独提供。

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
delivery7 templates
# 以下为三种基础用法，每个工程只执行一次 init。动态派单另见下文
delivery7 init --template master-detail --name 费用报销
# delivery7 init --name 办公用品申领
# delivery7 init --template amount-tiers --name 采购分级审批 --limits 5000 50000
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

`inspect --app <应用ID>` 可独立只读盘点 BO、表单、流程、视图数量，不需要本地项目。其他操作按 `--project` 定位工程。`verify` 与生成的 `verify.py` 执行相同的只读检查。单表及主子表模板的 `exercise` 会真实办理一张测试单，提交两条意见。分级模板默认办理四张。已有本次实例时只沿该实例继续核对，不另起一单。单表及主子表默认单号 `TEST-<应用短标识>-001`、金额 `123.45`。分级审批追加序号。首次验收只在专用空台账上执行。更改业务字段、节点拓扑或多单场景时需要相应的验收逻辑，不能直接复用双节点断言。

## 选择模板与验收数据

`templates` 离线列出可用模板。默认 `simple` 保留单主表申报、复核和已办结台账。`master-detail` 增加一个明细 BO、表单网格和两个节点上的 [ValidateLines](../delivery/templates/ValidateLines.java.in)。表名取模型保存回执，复核人取本实例 `reviewer` 的业务账号。项目名称、模型标题和分类可在建模前调整。金额、项目和意见按 `delivery.json` 的 `acceptance` 配置，例如采购申请可使用下列数据，保留原有流程、表单和视图引用。

```json
{
  "amount": "123.45",
  "lines": [
    {"ITEM_NAME": "打印纸", "COST": "80.00"},
    {"ITEM_NAME": "文件夹", "COST": "43.45"}
  ],
  "comments": ["提交采购申请", "复核采购明细，同意"]
}
```

- 自动验收限定一页 1 至 20 行。金额用十进制字符串，正数且至多两位小数。发起前核对合计。先保存主表，再在空网格新增临时行、修改、验证旧版本被拒、按当前版本删除该行，最后逐行保存正式数据。复核时比较全部项目与金额，包括重复项，并核对列、行和增删权限。
- 两个节点的 `TASK_BEFORE_COMPLETE` 按实例读取已保存的主表和 1 至 100 行明细，用 `BigDecimal` 比较合计。此处只校验当前单据。多子流程齐套等待另用中断信号。`DELIVERY_LINES` 表示最近一次校验的行数和金额。办结复验读取这一快照、申报回执、两条意见和已办结台账，不逐行重查历史明细。改字段编码时同步调整事件和验收脚本。
- 同平台的业务键可能跨应用冲突。新工程用应用 ID 摘要区分单号，旧工程沿用已保存值。若 `INSTANCE_CREATE_FAILED`，先核对日志是否明确为 `AWS_WFC_PROCESS_UN1` 拒绝插入，回查原单、待办、台账和本地状态。仅在确认未创建后留存失败记录并修正新单号。超时或结果不明时保留 `pending`，不能换号重试。

## 采购金额分级审批

`init --template amount-tiers --name 采购分级审批` 生成带主子表的三级采购审批。可选 `--limits 5000 50000`，两个值为递增的正整数元，最大 9999999999。只在初始化时指定。模板同时生成排他网关、条件标签和四张边界单。修改已有工程前先查模型状态，不要在原目录重复初始化。

| 主表已保存的 AMOUNT | 网关出线 | 申报后的顺序 |
|---|---|---|
| 不超过下限 | `<=` 下限 | 小额部门审批 |
| 大于下限且不超过上限 | 唯一默认线 | 部门审批 → 财务审批 |
| 超过上限 | `>` 上限 | 大额部门审批 → 大额财务审批 → 总经理审批 |

使用 `BO_DATA` 读取实际主表 `AMOUNT`，两条显式条件互斥。每条线上直接配置所需审批节点，最后汇聚办结。各节点名称唯一，审批节点全部只读，申报及分支节点都绑定本应用的明细校验事件。模板复用同一普通 `reviewer` 办理所有审批，适于验证选路和各节点权限。不同岗位间的身份隔离需另配独立人员并扩展验收脚本。

`exercise --apply` 真实发起四张单，每张含两行正式明细。各张单号和实例在 `.delivery` 中独立记录。开始下一单前检查台账恰好包含前面已办结的单据，当前未办结单不能出现。`verify` 只读回查每位办理人的任务历史和正式意见，按任务实例 ID 对应意见，按完成顺序核对路径，并比较台账单号、金额及合计。`acceptance.cases` 支持 1 至 10 张不同单号，每条 `route` 为申报起始的 2 至 4 个不同节点，`comments` 与节点逐一对应，整组须覆盖所有人工节点。金额边界和实际任务不符时停止，不能自动替换预期路径或换人代办。

## 采购动态派单与认领

`dynamic-purchase` 沿用金额分级、四张边界单和两名已登记的普通账号。两人都要有启动权，并属于同一个已核对的测试角色。角色 ID 从测试组织创建回执获取。安全组授予启动权限，组织角色用于认领，二者不能混用。本模板不自动修改组织，也不为测试账号赋主管权限。共享待办可能对该角色其他成员可见，优先使用专用测试角色和测试数据。

```bash
# 使用前文的 delivery7 函数和一个全新的项目目录
delivery7 init --template dynamic-purchase --name 采购动态派单
delivery7 create --claim-role "$ROLE_ID" --apply
# 继续执行 models、build、deploy、grant、exercise、verify
```

- `create` 将角色绑定保存在项目的本地实例状态，`${claim.id}` 在计划时解析。`acceptance.cases[].starter` 选 `submitter` 或 `reviewer`，另一位负责该单的所有审批。两人交替发起，禁止借用管理员身份。仅限双人互审测试，不能用于多岗位分权。
- 主表 `APPROVER` 为单选人员控件。业务通道的普通字段保存未开放 `AddressUser`。自动验收发起时传 `DELIVERY_PICK`，申报节点的 [RoutePurchase](../delivery/templates/RoutePurchase.java.in) 先校验明细，再按两个已绑定账号、发起人及角色检查目标 UID，写入空白人员字段后回读。已有选人必须与指定对象一致。审核节点复查办理人和保存的人员字段。`DELIVERY_ASSIGNED` 用于复验。此路径验证变量经节点事件写到 BO 后由 `formUser` 读取，未测试浏览器手动选择或平台直接按变量派单。
- 部门与总经理节点采用 `formUser`，限定实际主表的 `.APPROVER`。财务采用 `claimRole`。自动认领前分别以两个普通账号查 `includeClaimable=true`，要求同一流程实例、同一节点、同一任务和角色。由本单指定审核人认领后，检查申请人的候选任务消失、办理人唯一、任务归属正确，再提交正式意见。只有认领发生时能检查候选列表，办结后 `verify` 只核对已保存的模型、变量、意见、任务历史和台账。`roleNodes` 表示路径上的角色节点次数。
- 若角色、办理人或候选任务不符，先核实两人的实际组织角色和候选列表。遇到 `pending` 保留现场，按原任务 ID 回查认领状态，不重发或以后台身份代办。角色认领与部门主管、上级部门主管路由是不同机制。

## 三级组织和主管审批

`department-leader` 提供两种初始化方式。在新测试工程中二选一。`hierarchy` 会真实新增组织数据，只有明确需要独立组织试验时才运行。

### 核验平台选人规则

```bash
delivery7 init --template department-leader --name 主管规则复核
delivery7 create --apply
delivery7 hierarchy --apply
delivery7 models --apply
# 继续 build、deploy、grant、exercise、verify
```

`hierarchy` 创建独立测试公司、角色、总部、区域、两个小组和五个普通测试账号。总部、区域及采购组各一名主管，采购组与无主管组各一名员工。先由 `org.user.create` 确认账号为本次新建，才允许 `org.bootstrap` 设置其主管关系。使用随机后缀，不接管既有账号。已记录的组织不会重建。若只完成部分步骤，请保留 `pending` 和 `orgParts` 核对现场，禁止盲目重复创建。新角色不自动获得启动权。应用卸载不会清理组织。

该模式生成两份流程。`leader` 使用原生 `deptLeader`，只查模型，没有启动或办理。`process` 是独立的双人规则复核流程，只有它使用 `grant` 和 `exercise`。普通申报人的 [CheckLeaders](../delivery/templates/CheckLeaders.java.in) 节点事件读取真实组织，向平台 `manager.ProcessCreater` 传入只提供申请人、申请部门、空实例号的内存测试对象。没有使用测试人员会话。`verify` 核对 `LEADER_CHECKS` 快照和复核单的两条意见及台账，不重新执行实时选人。`nativeTaskVerified=false` 表明未验证主管收到和办理待办。

7.1GA 单节点测试中，固定 `isSupportMap=false`，无个人汇报对象。`layer` 按包含当前部门的层数计算。采购员查本层返回采购主管，`up2down` 查两层和三层分别返回区域与总部主管。空组员工查本层无人，`down2up` 查两层找到区域主管。采购主管自己发起，`down2up` 查一层、两层均返回本人。`down2up` 三层 `all` 依次返回采购、区域、总部主管。`find` 找到即停，不能据此认为会自动排除本人。

### 按业务要求限制审批范围

已有合适的普通申请人与主管账号时，使用 `delivery7 init --template department-leader --leader-policy parent --name 上级主管审批`。沿用普通工程交付步骤，**跳过 hierarchy**。设置 `submitter` 为申请人、`reviewer` 为预期主管。必须预先核对人员、范围与启动权限，预期账号不决定派单。实际主管与预期不符时停止，保留原任务排查。

[AssignLeader](../delivery/templates/AssignLeader.java.in) 取申请人主部门，排除本人、停用及非本部门主管，按策略计算实际人员，覆盖主表 `APPROVER` 再回读，平台用 `formUser` 派单。审批时重新核对人员及字段。`local` 仅查本部门，`parent` 只查直属上级部门，上级无人不回落。`nearest` 从本部门向上最多十层。无候选、同层多候选、部门跨公司或循环时停止。只考虑主部门，不含兼任及个人汇报对象。三种策略均通过模拟 SDK 测试，事件使用 7.1GA 实际 SDK 编译通过，尚未实测主管登录签批。

## 合同并行审查与会签

新工程执行 `delivery7 init --template contract-review --name 合同联审`，按前文完成 `create → models → build → deploy → grant`。`exercise --apply` 真实办理两张测试单。需要演练增减人时，首次改用 `delivery7 exercise --apply --participant "$TEST_UID"`，指定与两名办理人同公司、已启用且不同于两人的第三个普通测试账号。脚手架不会自动创建该账号。该操作会向第三人实际下发待办，在其未办理且两名原成员都未签署时移除。仅使用专用测试账号，不能传实际业务人员。已完成的实例只做核对，不补做增减人。

| 阶段 | 建模与验收 |
|---|---|
| 专业审查 | 申报后并行分出业务、财务、法务三条路径。A 兼办业务和法务，B 办财务。两单反序完成，按节点和账号定位任务，三条都办完才汇聚。 |
| 合同会签 | 同一节点 `sign=parallel`，全员完成，启用 `manageParticipants`，不显式传 `completionCondition`。两个自定义前进菜单为“同意”和“不同意”。一票反对仍等待另一人提交。 |
| 核对票决 | [节点事件](../delivery/templates/ContractVote.java.in)读取本轮正式意见，按名称筛选“合同会签”，核对两名指定人员、不同任务 ID 和明确菜单。仅忽略增加人员、删除人员两类动作。把结论写回主表 `VERDICT` 和变量 `CONTRACT_VERDICT`。字段需保留在表单配置中并设 `isDisplay=false`。 |
| 归档或修订 | 只有 `APPROVED` 走双人 50% 完成率归档，B 提交后 A 的归档任务历史为 `delete`。`REVISE` 走修订登记后正常结束，未进入归档。两单都计入已办结台账，统计批准金额时要过滤结论。 |

本机 7.1GA 实测批准单 12000.02 元、修订单 8000.01 元，共 16 条任务意见，其中 4 票，另有增减人动作各一条。并签任务数 2 → 3 → 2，原两条任务 ID 保持不变。[只读复验](../python/examples/contract_7.py)核对模型、正式意见、双方任务历史、结论、台账、合计和零待办。增减人发生时才检查中间任务集合。遇到 `pending=contract.participants` 先回查原任务、成员与操作记录，不能重放。

本例限定双账号、单轮会签、两名最终签署人。未验证三个独立岗位的隔离、第三人实际投票、驳回重提和并发提交。50% 用于双人归档的任务完成率，与按同意票比例表决分开。`addParticipant` 和 `removeParticipant` 调整并签成员，与普通单人任务的临时 `addSign`、`finishSign` 不同。此模板只支持严格 `verify`。

## 年度预算总分总

`delivery7 init --template annual-budget --name 年度预算归集` 生成总计划、部门预算、支出明细三个 BO，两张表单、两个流程和两张已办结台账。按前文执行 `create → models → build → deploy → grant → exercise → verify`。`grant` 对总计划和子预算都授权，安全组内全部成员获得对应启动权。请只在专用测试应用中使用。申报人 A 对应 `submitter`，B 对应 `reviewer`。所有业务操作按各自普通身份办理，`exercise` 另用管理连接只读 `diagnostic.process.snapshot` 核实实际订阅。

建模前调整 `delivery.json` 中 `acceptance.year`、唯一计划编号 `number` 和 `scopes`。清单在下发时写入总表 `SCOPES`，每项为 `编码:名称:A或B`，逗号分隔。每个范围指定一个编制人，由另一人复核。支持 1 至 8 项，编码须唯一，整串最多 120 字符。金额为两位小数的字符串，测试脚本将 1 元列为管理费用，余款列为项目支出。配置 `draft` 会先提交初稿、退回编制节点重编，再按 `amount` 更新原明细。示例片段如下。

```json
{
  "scopes": [
    {"code":"RD","name":"研发部","owner":"submitter","amount":"150000.25"},
    {"code":"MKT","name":"市场部","owner":"reviewer","draft":"85000.15","amount":"80000.15"},
    {"code":"OPS","name":"运营部","owner":"submitter","amount":"49999.60"}
  ]
}
```

- `计划下发` 的 `TASK_AFTER_COMPLETE` 投递下发工作。父流程停在按实例订阅的中断信号等待节点。`TASK_BEFORE_COMPLETE` 只校验初始计划、清单或子单明细并绑定复核人，不在父确认节点拦截齐套。
- [BudgetRollup](../delivery/templates/BudgetRollup.java.in) 先确认父订阅，冻结 `BP_MANIFEST`，按 `PLAN7:<父实例ID>:<范围编码>` 查找、复用或创建子单，保存 `BP_CHILD_<编码>`。子流程写入 `BP_PARENT` 和 `BP_SCOPE`。复核人按受控的另一普通账号写入原生人员字段，禁止子单独立提交。
- 子流程的 `PROCESS_AFTER_COMPLETE` 回查正常结束实例，复核父子归属并以明细重算 `FINISHED_N` 和 `AMOUNT`。只有全部正常办结才执行 `signalEventReceived(信号名, 父实例ID)`。退回期间原来的子单继续活动，初稿不参与合计。集团财务汇审、集团确认均只读。
- 本机实测进度为 0 → 150000.25 → 150000.25（退回）→ 230000.40 → 280000.00。等待阶段订阅 ID 一致且无人待办，齐套后只出现一条财务待办。11 条正式意见、3 行部门台账及 1 行总台账通过。[验收脚本](../python/examples/budget_7.py) 的 `verify` 核对本地保存的等待阶段证据、线上绑定、终态、正式意见和两个台账，无法从已办结流程重新观察过去的订阅。仅支持严格复验。
- 单节点测试实现使用有界内存队列及单 JVM 串行归集。重复下发、重复回调及非正常结束不计入合计由模拟 SDK 测试覆盖。未验证集群、停机恢复、并发重编或已办结后新一轮追加。超时或队列异常先核对订阅、日志、清单、业务键、变量与实际子单，不盲目重发、广播信号或清除 `pending`。生产化还需持久补偿和跨节点协调。

## 可恢复年度预算

`init --template annual-budget-durable --name 可恢复年度预算` 在普通年度预算的 9 个模型上增加归集任务 BO。回调按父实例读写 `ROLLUP:<父实例ID>` 记录。`RUNNING` 可持续到最后一项完成，`DONE` 表示已发送并确认消费定向信号，随后还可能有财务和集团任务。异常分支尝试记录 `FAILED`，不能保证数据库故障时一定写入。`ATTEMPTS` 在每次写状态时加一，包含写 `DONE`，不能当作失败重试次数。没有独立调度器、自动续跑或跨 JVM 互斥。

### 归集任务只读 MCP

v0.1.18 的 [BudgetStatus](../delivery/templates/BudgetStatus.java.in) 只读当前应用绑定的归集表。旧持久版测试工程先核对 `audit`，将模板中的 `@APP@` 替换为工程应用 ID，保存到 `src/main/java/<应用包路径>/controller/BudgetStatus.java`，按原流程 `build` 和 `deploy`。保留原有状态、模型和业务 JAR 备份，不重新初始化或重办预算。普通年度预算不具备这张表。

在运行包根目录执行以下命令。`project` 指向已部署的持久版工程，连接使用本机同实例的管理员登记项。单次查询和独立 stdio 服务使用[同一入口](../python/examples/budget_status_7.py)。该服务单独配置，一个进程绑定一个工程，发布 `budget_rollup_status` 和 `budget_rollup_scan`。原 Java MCP 1.0.4 的 50 项工具清单不变。

```bash
python/.venv/bin/python -E -s python/examples/budget_status_7.py --project "$project" --state FAILED
python/.venv/bin/python -E -s python/examples/budget_status_7.py --project "$project" --parent-id "$parent"
python/.venv/bin/python -E -s python/examples/budget_status_7.py --project "$project" --idempotency-key "ROLLUP:$parent"
python/.venv/bin/python -E -s python/examples/budget_status_7.py --project "$project" --stdio
```

MCP 参数 `parentId`、`idempotencyKey`、`state` 至少提供一个，多个条件取交集。状态只接受 `RUNNING`、`DONE`、`FAILED`。`limit` 默认 20，范围 1 至 50，按更新时间倒序。`truncated=true` 时仍可能有更早记录，按具体父实例查询。空结果仅表示当前条件没有命中。接口不返回原始错误正文、账号和会话。普通账号不能调用 `${appId}_budget_status`。

| assessment | 处理 |
|---|---|
| `ROLLUP_DONE` | 状态为 DONE，已归集数、正常办结子单数和清单数一致，等待订阅已消费。另看 `ended` 区分父流程是否办结。 |
| `WAITING_FOR_CHILDREN` | 父实例仍有定向订阅，已归集数和当前正常结束数相同，仍有子单未结束。核对未办子单。 |
| `CHECK_CHILDREN` | 关联、子单状态或完成数不一致。先等待事务提交并复查子单，不立即补发。 |
| `CHECK_PARENT` | 父状态、等待订阅、错误或计数不符合预期。核对日志及实际活动任务。 |
| `CHECK_FAILURE` | 已写 FAILED。用错误类型与更新时间定位日志。查询不会触发补偿。 |

本机实测已有一条 DONE，按父 ID、幂等键和状态均命中，`stateWrites=5`，实际正常结束 3 项，归集 3 项，父实例已结束。FAILED 和不匹配组合返回空，普通账号被拒。失败和等待分类用模拟输入测试。严格 `verify` 还要求该父实例命中唯一 DONE 记录、关联匹配且父流程已办结。读取多张表期间可能发生状态变化，人工处置前应再次核对。

## 单计划受控补偿

适用于 7.1GA 单节点持久预算应用。新建 annual-budget-durable 工程含 [RepairController](../delivery/templates/RepairController.java.in)、[BudgetRepair](../delivery/templates/BudgetRepair.java.in) 和配套 [BudgetRollup](../delivery/templates/BudgetRollup.java.in)。旧工程先比较这三份源码，替换包名占位符，保留项目定制，再按原流程构建和升级预算应用。控制器要求平台系统管理员。原只读状态服务保持独立。

先用预算状态工具确认异常。[补偿入口](../python/examples/budget_repair_7.py)按工程绑定，默认 stdio 仅提供 `budget_repair_preview`。获准执行单计划补偿后才加 `--enable-apply` 开放 `budget_repair_apply`。CLI 可分两次使用。

```bash
repair7() { python/.venv/bin/python -E -s python/examples/budget_repair_7.py --project "$project" "$@"; }
repair7 --parent-id "$parent"
# 核对范围、金额、订阅和是否发信号后执行
repair7 --parent-id "$parent" --preview-id "$preview" --wait-id "$wait" --enable-apply --confirm REPAIR_ONE
```

预览只接受父 ID。无差异返回 NO_CHANGE。有变化时核对 startScopes、beforeAmount、amount、completed、expected 和 signal。执行需同一管理员的 parentId、previewId、waitId 和 confirm=REPAIR_ONE。预览五分钟有效，最多保留 128 份，应用重载即失效。只启动已绑定且未启动的子实例，不补建缺失实例。核对业务键、父子变量、责任清单、编制人、已完成金额和原等待任务。仅全部正常结束才投递定向信号。异常终止、绑定错误、父单已结束或订阅已变化时停止。

STALE_PREVIEW 和 INVALID_PREVIEW 需先回查再预览。OUTCOME_UNKNOWN 表示可能已有部分操作生效，先核对父子实例、订阅、归集记录和日志，禁止直接重放。已确认提交后若中断在归集检查点，恢复后再运行 exercise 可回查下一个检查点，并继续剩余人工任务，仍需业务办理授权。verify 只读。单 JVM 锁与一次性预览不能保证集群一致性、跨服务事务回滚或自动补偿。

## 绑定与保护范围

- 工程内 `event`、`controller`、`job`、`atform`、`service` 平级。应用插件类置于根包。局部节点事件 `SubmissionEvent` 挂在申报节点 `TASK_AFTER_COMPLETE`，只在配置的流程定义下写回 `DELIVERY_RECEIPT`。确认回执等于当前实例 ID，才能进入复核验收。
- 每个模型按清单顺序执行 `model.plan → model.validate → model.apply → model.discover`。`${bo.name}` 使用 BO 实际名称，`${form.id}` 和 `${process.id}` 取实际保存 ID，`${reviewer.uid}` 取对应业务别名。不能把临时 UUID 当作保存结果。模型集合建完后再取摘要，避免表单保存规范化 BO 导致误判。可用完整值占位符引用已保存的其他模型。支持本应用的串行、金额分级和合同联审模板，事件类限本应用 `event` 包。
- 构建前核对实际 ID、模型摘要、节点与事件；将 `*.id`、`*.uid` 和主子表所需的两个 BO 实际表名生成到 `src/main/resources/delivery.properties`，校验 JAR 内的资源和事件类。工程、包和备份含现场映射，仅本机保留。不要在源码中保存密码、SID 或引导配置。
- 部署仅针对当前工程，核对已装应用名称、版本、当前构建、现场 JAR、待处理介质及新包摘要。只组装当前 BO、表单、流程、视图、模板和业务 JAR。保留 `installDate`，只增加构建号。含其他第三方 JAR、自定义 Web 文件等非模板资产时会停止。最大上传 700 KiB。平台原生升级后回读运行状态、JAR 和模型基线。JAR 未变时不重复升级。
- `.delivery/<实例标识>/state.json` 保存应用来源、模型映射、最后计划、构建、验收实例及待确认步骤。每次写入前记录 `pending`。发生超时、应用变动或异常时，先运行 `audit`，按计划、模型、应用、业务键或待办回查真实状态；不自动清除 `pending`，不要盲目重放。锁仅作用于同一工程目录。`build-N/before` 是升级前安装目录副本，不包含数据库。涉及回退时同步核对模型、授权和已有单据。不要直接删除现场应用。

## 本机验证

动态采购在同一 7.1GA 单节点复用两个普通账号和现有角色，四张单轮换发起。人员字段派单、三个财务共享节点的认领办理、历史任务和意见、4 行台账与 110000.02 元合计通过，流程摘要一致。两人互审仅用于验证路由机制。未验证独立部门主管、上级部门主管、三岗位分权及浏览器操作。[离线事件测试](../python/tests/test_delivery_route_java.py)覆盖空选人、自审、第三人、角色不符和人员字段不一致，未在平台提交这些异常单据。

分级采购按默认门槛完成 5000.00、5000.01、50000.00、50000.01 元四单，各有两行明细。含申报分别经过 2、3、3、4 个人工节点。普通账号的历史任务顺序、12 条正式意见、4 行已办结台账、合计 110000.02 元和零待办均通过。严格复验时模型摘要一致。自定义门槛只覆盖离线生成和测试。

独立空应用已验证创建、四模型回读、事件部署、启动授权、双人办理、正式审批记录、金额合计及重复验收。另以三部门预算应用验证只读盘点。`verify.py` 验证平台与网关返回，不覆盖真实浏览器页面交互。

主子表费用报销实测完成五模型绑定、两个局部事件类打包、临时行增改删和旧版本拒绝。两名普通用户分别申报与复核，复核主表及明细只读。两行合计 123.45 元，办结后两条意见、零待办、一条台账。[离线事件测试](../python/tests/test_delivery_lines_java.py)使用模拟 SDK 覆盖空行集、100 与 101 行、非法金额、空项目和合计不符，未在平台提交错误金额。另用采购申请项目验证两行 200.30 元的完整办理与严格复验。未覆盖采购特有规则和合同业务。

### 模型变化与单据复核

费用报销首次办理通过，随后严格复验提示 `MODEL_DRIFT`，范围为流程。部署前后磁盘流程文件相同，但未留存该次初始设计器定义，原因尚未确认。新工程同时保存流程各段摘要以便比较，原始摘要仍是严格校验依据。`audit`、`verify` 和所有后续写操作遇到模型差异都会停止。

若只有 `process` 摘要变化且节点事件核对通过，可用 `delivery7 verify-record` 对已经办结的单据做独立只读核对。结果为 `RECORD_ONLY`，同时输出 `modelStatus` 和 `differences`。不能加 `--apply`，不能写回基线，不能作为模型通过的依据。其他模型差异、节点异常或有未确认操作时仍然停止。

## 预算只读巡检

在持久预算工程的状态服务调用 `budget_rollup_scan` 或使用 [CLI](../python/examples/budget_status_7.py)。

    python/.venv/bin/python -E -s python/examples/budget_status_7.py --project "$project" --scan --rounds 3 --interval 60

默认一轮，最多 100 轮，两轮之间等待 10–3600 秒。CLI 的 findingCount 是本轮异常数，findings 仅输出新增或变化项，进程退出即清空去重记录。单次 MCP 调用返回当轮全部发现。查询失败应重新巡检。

按 RUNNING、FAILED、DONE 顺序各取最近 limit 条（默认及上限 50），按父实例去重。PARTIAL 时查看 truncatedStates，按已知父实例补查窗口外记录。WINDOWS_READ 仅表示各窗口未截断，跨状态读取没有事务快照，也无法发现从未写入归集表的计划。

正常等待不报错。子单完成数领先或齐套仍等待时，默认隔 5 秒复读 RUNNING（delay 或 --delay 可设 1–30 秒）。两次一致才建议 PREVIEW_ONE，变化或移出窗口时标记 RECHECK，按父实例重新查询。失败、关联异常等标记 MANUAL_REVIEW。巡检不创建预览、不写业务，后续按[单计划受控补偿](#单计划受控补偿)核对原订阅和金额。

## 可配置总分总

7.1GA 单节点，新建独立工程。复制[采购配置](purchase-plan.json)，用[生成入口](../python/examples/delivery_7.py)调用[配置校验](../python/examples/plan_7.py)。

    python/.venv/bin/python -E -s python/examples/delivery_7.py init --template plan-rollup --plan docs/purchase-plan.json --name 采购需求 --app com.awspaas.user.apps.planexample --project "$project"

只在 init 传 --plan。先看生成的 delivery.json，再按上文 create、models、build、deploy、grant、exercise、verify 执行。grant 同时开放两个流程的启动权，选定测试组后再执行。exercise 会实际提交测试单。已有工程不重复 init，改原 JSON 不影响已部署应用。

- 必填 number（1–36 位大写字母、数字、短横线）、year（20xx）、scopes（1–8 个，编码唯一，责任清单合计不超过 120 字符）。范围填 code、name、owner、lines。owner 取 submitter 或 reviewer，对方复核。actors 可映射到两个不同的普通账号别名，默认同名。总计划由 submitter 下发和确认，reviewer 汇审。
- 每个范围的验收数据填 1–10 行，item 在范围内唯一，value 是两位小数的正数字符串。draft 可指定退回前的初稿值，退回前后小计须不同。小计最多 12 位整数。归集依赖正常办结的子单，明细改变后复核并重算，齐套时按父实例发送中断信号。
- scopeTitle、itemTitle、metric、reviewTitle、confirmTitle 设置显示名。只支持单个数值求和，沿用 COST 和 AMOUNT 物理字段。范围和明细是验收输入，人工下发的范围取实际表单责任清单。复用[等待与台账验收](../python/examples/budget_7.py)、[巡检](#预算只读巡检)和单计划补偿。

## 责任子表动态派单

7.1GA 新建独立工程时可用[责任子表模板](../python/examples/roster_7.py)。

    python/.venv/bin/python -E -s python/examples/delivery_7.py init --template plan-roster --plan docs/purchase-plan.json --name 动态责任计划 --app com.awspaas.user.apps.rosterexample --project "$project"

沿用上节交付步骤。两个计划模板都会给新建工程的验收单号追加应用摘要，避免跨应用业务键重复。既有工程保留原编号。

1. 父单新增责任行，填唯一范围编码和名称。在上方选部门、负责人、复核人，输入已有范围编码并移出焦点，核对目标行再保存。选择器用于辅助录入。派单读取绑定父实例的责任表，直接填账号且留空部门时使用负责人主部门。
2. [服务端](../delivery/templates/PlanRoster.java.in)按编码排序，检查 1 至 8 行、同公司有效普通用户、负责人主部门、禁止自审。负责人需有子流程启动权。父计划由配置的 submitter 下发，汇审由 reviewer 办理。下发时冻结 BP_MANIFEST，子单编制、归集和补偿均重新核对。汇审和确认阶段的责任行只读。
3. 自动验收直接填普通列，两个账号交叉复核，有余量时插入后删除临时行。平台实测两行派两单。主表选择器和 blur 事件已回读，脚本用模拟表单测试。真实页面选人、第三人复核及移动端尚待验证。

### 流程摘要变化与增量保存

本节适用于包含该改动的 7.1GA 源码。已有 v0.1.18 一体包和 Java 1.0.4 发行附件未替换。更新服务端后先刷新发现结果。流程摘要递归排序 JSON 对象键，仅排除顶层 uuid，保留数组顺序、嵌套 ID 和设计器编码文本。旧摘要可能整体失配。旧计划须重新生成并校验，已有工程先比对同一实例、同一流程版本的历史内容和现状，缺少历史定义时不能自动认可现状。

新工程的本地基线增加按元素、路由、表单、菜单、事件及连线分组的摘要。已有两份同版本 model.discover 结果时，可在运行仓库根目录执行[只读对比](../python/examples/process_drift_7.py)。

    python3 python/examples/process_drift_7.py before.json after.json

输出的 element 后缀使用元素 ID 的摘要前缀。laneOrder 表示同一泳道成员顺序变化，laneMembers 表示成员变化，revision 包括版本和修改时间。SAME_CONTENT 只说明对比输入剔除顶层 uuid 并排序对象键后相同。NO_DETAIL_BASELINE 表示旧工程没有细分摘要。TRUNCATED 表示结果超过 30 项。原始定义只在本机受控目录短期保留。诊断不改写基线，也不放行 MODEL_DRIFT。

同一 JVM 内按具体流程定义 ID 限制并发保存。原生校验后、保存前复读服务端基线。PLAN_BUSY 先回读，STALE_BASELINE 重新规划。仅改流程属性时还会回读检查名称、分类、分组名、默认标题和审批图。PROCESS_READBACK_MISMATCH 表示已发生保存但结果不符，停止发布，核对实际版本和节点后再决定修正方式。原生设计器并不参与 JVM 锁，最后读取和实际写入仍非原子操作。

### 存量表单增量更新

本节针对 7.1GA 开发源码，不代表已发布的 v0.1.18 安装包。FORM UPDATE 的计划记录当前表单和已绑定 BO 摘要。校验时与保存前核对，旧计划没有关联 BO 基线时须重建。不要用其他表单的 baselineFormId 作为更新底稿。

- 新增物理列先单独 BO UPDATE，核对字段类型、长度和其余列，再重新读取表单，按实际设计器布局编制新计划。只在表单请求里传入不存在的主 BO 字段会返回 FORM_BO_FIELD_MISSING。不要将默认文本控件直接替换成另一组件类型。
- 仅修改已绑定子表的 gridSetting 时省略 fields。显式 fields 仍表示完整业务列清单，不能只交一列；空清单拒绝。只传 name 时保留已有列的标题、组件和长度。脚本增量用 scriptPatch。
- STALE_BASELINE 时对照主表和所有子表，不只看表单摘要。PARTIAL 表示不能确认完整成功，先回读控件、布局和 BO，再决定如何修复，不重放原请求。见 [Java 回归](../java/aws7/src/test/java/com/awspaas/user/apps/tools/mcpserver/service/FormIncrement7Test.java)。

### 实体 BO 更新与关联检查

7.1GA 开发源码在实体 BO 字段 UPDATE 的计划、校验、保存前和保存后调用[关联检查](../java/aws7/src/main/java/com/awspaas/user/apps/tools/mcpserver/service/BoImpactGuard7.java)。新建、删除、索引和 BO 视图变更走各自路径。当前公开安装包 v0.1.18 未包含此改动。

- 计划的 impact.relatedModels 给出 forms、processes、windows 数量。管理员可用 model.impact 按 BO 实体全名查看同应用静态引用。动态 SQL、脚本拼接、跨应用、移动端及全局事件需要另查。扫描有缺口时先查 coverage.gaps。未解析线索见 coverage.unresolved。
- 旧计划缺关联基线或关联清单、摘要改变时，重新读取并规划。BO_IMPACT_INCOMPLETE 表示无法完成校验，可能由同应用中其他模型读取失败引起。
- 保存后的 BO_RELATED_DRIFT 标明关联模型及变化类型。BO_IMPACT_UNVERIFIED 表示保存后的复查未完成。两者都按 PARTIAL 处理，saved=true 时先回读实际设计，避免重放。字段标签同步等预期变化也可能触发提示。请用 form.describe 核对列的 required、readonly、display 和事件，再决定是否另建修复计划。检查不自动回滚，也不提供跨模型原子锁。

### 子表空规则导致影响扫描失败

7.1GA 的 FORM 快照可读但 PC 设计器返回 500 时，开发版会检查子表 ruleControl。发现空数组时，form.describe 和 model.impact 的 coverage.gaps 会提示 FORM_GRID_EMPTY_RULE_ARRAY。先核对原生设计器日志，扫描仍保留缺口，读取不会改写模型。只在确认规则为空并备份后，才按具体表单和子项修复为对象。非空数组不得直接清空。修复后复查表单、影响范围和新计划。参见[错误分类测试](../java/aws7/src/test/java/com/awspaas/user/apps/tools/mcpserver/service/FormDescribe7Test.java)。

### 网格字典列来源核对

7.1GA 开发源码的 form.describe 对本地 AWSDBData 取数配置做静态解析。简单单表沿用 sourceBo。带别名或联表时检查 source.columns 各项的 sourceBo、sourceField、name 和 targetName。model.impact 按物理字段反查时，DICTIONARY_SOURCE 中 column 为物理列，output 为查询结果名，target 为回填目标。重复别名、计算列和无法确定来源的列不推断。SQL_SOURCE_PARTIAL 表示只有部分列可确认，SQL_SOURCE_UNRESOLVED 表示没有确认直接来源。另查 review 中的过滤和表达式线索。此功能不执行 SQL 或公式，不改变字典创建入口的限制。见[解析器](../java/aws7/src/main/java/com/awspaas/user/apps/tools/mcpserver/service/GridProjection7.java)和[回归测试](../java/aws7/src/test/java/com/awspaas/user/apps/tools/mcpserver/service/GridProjection7Test.java)。

### 影响分析中的表单关联范围

7.1GA 开发源码的 model.impact 在 coverage.unresolved 每项上增加 formScope，并在 coverage.unresolvedByFormScope 汇总提示条数。direct 表示该表单直接绑定目标 BO，indirect 表示存在可识别的间接引用，reviewOnly 表示只有静态线索，unmatched 表示本次未识别到该表单与目标的关联。表单级命中不证明该提示涉及指定字段。未命中也不能排除动态依赖。原始提示保留，扫描缺口仍看 coverage.gaps，写入前的完整性要求不变。旧版没有这些字段时按 formDefId 与 forms[].binding 核对。见 [分类实现](../java/aws7/src/main/java/com/awspaas/user/apps/tools/mcpserver/service/ModelImpact7.java)及[回归测试](../java/aws7/src/test/java/com/awspaas/user/apps/tools/mcpserver/service/ModelImpact7Test.java)。
