# 7.1GA 任务表单、子表与数据视图

1.0.4 构建增加六项业务工具。1.0.3 已发布 44 项，升级包后按 `sync_preview` 检查差异，选择本表六个动作做增量同步，并用 `tools/list` 核对实际可见范围。旧环境不要重新全量初始化。`business` 通道使用普通业务身份，`inspect` 和 `app-admin` 不提供这六项。命令执行后由 Java 取得调用人会话，按本人活动人工任务、表单与行权限继续校验。

| MCP 工具 | 动作 | 必填参数 | 返回与限制 |
|---|---|---|---|
| `form_runtime_get` | `form.runtime.get` | `taskInstanceId` | 默认主表、可见基础字段 `values`、字段可写映射 `editable`、`readonly`、`grids`、`revision` |
| `form_runtime_save` | `form.runtime.save` | `taskInstanceId, revision, values` | 合并可写基础字段，保存后回读，返回 `saved` 和新 `revision`，不会提交任务 |
| `form_grid_list` | `form.grid.list` | `taskInstanceId, boName` | AjaxTable 的 `items`、行 ID、行版本、编辑和移除权限、分页 |
| `form_grid_save` | `form.grid.save` | `taskInstanceId, boName, values` | 每次一行。新增时省略 `rowId` 和 `revision`，修改时两者都传，返回行 ID 和新版本 |
| `form_grid_remove` | `form.grid.remove` | `taskInstanceId, boName, rowId, revision, confirm` | 只允许移除本人任务中可移除的行。确认值固定 `REMOVE_ROW`，回读行数和目标行 |
| `dw_query` | `dw.query` | `dwViewId` | 从子视图反查应用和流程组，以当前身份取数，仅返回可见列、总数与 `totals`。不开放任意 SQL |

## 操作次序

1. 从 `task.list.mine` 选择本人任务，使用 `form.runtime.get`。只传业务字段，字段名称按返回值原样使用。例子里的标识均需替换。

```json
{"taskInstanceId":"<当前任务>","revision":"<主表版本>","values":{"DOC_NO":"GRID-001","PURPOSE":"交通费","AMOUNT":120.5}}
```

2. 主表已保存后，以 `grids` 中的 BO 全名调用 `form.grid.list`。确认 `canAdd` 后新增一行。

```json
{"taskInstanceId":"<当前任务>","boName":"BO_EU_CLM7_DETAIL","values":{"ITEM_NAME":"交通费","COST":120.5}}
```

3. 修改前重新读列表，带上目标行的 `rowId` 和 `revision`。移除前还须核对 `removable` 和用户意图。分页默认 `page=1,pageSize=20`，每页最多 100，修改和移除沿用读到该行的页码与页大小。若新增后因分页或排序无法在当前页找到，先查列表，不重复新增。
4. 重新核对主表、明细和合计后单独执行 `task.complete` 并填意见。`dw.query` 使用 `model.apply` 返回的 `preview.dwViewId` 或通过模型查得的子视图 ID，可传相同的分页参数。统计列需设计时配置 `sumFields`。

`revision` 是任务、记录与可见字段值的摘要。冲突返回 `STALE_REVISION`，回读后再决定是否继续。节点内实例锁只协调本应用的 MCP 操作，不能排除原生页面或集群并发。请求被中断或已提交但无法确认结果时，先回读再判断。只读内容不进入幂等结果表，写入只返回状态和标识等信息。

支持 PC 默认主表和普通 AjaxTable 的文本、数字等基础字段，依赖服务端明确返回字段权限。隐藏、加密、系统字段和未识别组件不开放。复杂脚本联动、附件、树表、跨页批量编辑、历史任务表单和自定义筛选未覆盖。客户端脚本校验不能替代服务端校验。

## 新版设计器

新建窗口统一调用 `CONSOLE_M_DW_DESIGNER_CONFIG_OPEN`，检查 `designer-plus` 资源，再使用 `CONSOLE_M_DW_DESIGNER_JSON_SAVE`。普通视图沿用同组表单实体和 `dwType=1`，流程视图沿用实际流程组和 `dwType=0`，两者均为 `version=1.0`。只替换本次刚生成的默认视图，已有窗口追加时保留其他子视图。未自动迁移历史旧窗口。

## 验证范围

本机 7.1GA 单节点已通过 [1.0.3 → 1.0.4 升级](setup.md#5-本机-71ga-无交互升级)。原 44 项完整定义和发布绑定保持一致，新增六项后校验和有值，二次预览无差异。普通业务 `stdio` 可见 15 项业务工具及状态入口，实际执行了表单读取、保存、明细列表、新增、修改、移除及台账查询。过期行版本和复核员改额被拒绝，新单正常办结并有两条正式意见。新建普通和流程视图都使用新版入口。设计页初始化日志曾出现 `DataWindowUtil.hasDBImp` 的空 RDS 模型提示，实际视图保存与数据复验通过。未验证浏览器全交互、生产集群或成功发布后的完整降级。

单元测试见 [BusinessRuntime7Test](https://github.com/waywayxia/aws-bpm-platform-mcp/blob/v0.1.1/java/aws7/src/test/java/com/awspaas/user/apps/tools/mcpserver/service/BusinessRuntime7Test.java) 和[升级检查](https://github.com/waywayxia/aws-bpm-platform-mcp/blob/v0.1.1/python/tests/test_upgrade_7.py)。
