"""7.1GA local development delivery. Only scaffold-owned projects may be modified."""
import argparse
import asyncio
from contextlib import asynccontextmanager
from decimal import Decimal
import fcntl
import hashlib
import json
import logging
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import uuid
from xml.etree import ElementTree as ET
from zipfile import ZipFile, ZIP_DEFLATED

from jsonschema import validate
import first_install_7 as f
import process_drift_7 as process_drift
from app_lifecycle import prepare_upload
from aws_dynamic_mcp.aws_gateway import AwsGatewayClient, AwsGatewayError, GatewaySettings
from inspect_installed_7 import InstanceInspect
from instance_7 import Ordinary, guard
from route_7 import DEFAULT, unique
from instance_7 import service

TYPES = ("BO", "FORM", "PROCESS", "DW")
WRITES = {"hierarchy", "create", "models", "deploy", "grant", "exercise"}
EVENT = "SubmissionEvent"
MARK = "DELIVERY_RECEIPT"


def check(ok, code):
    if not ok:
        raise f.Stop(code)


def read(path):
    return json.loads(path.read_text(encoding="utf8"), object_pairs_hook=unique)


def store(path, data):
    path.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.NamedTemporaryFile(mode="w", dir=path.parent, encoding="utf8", delete=False) as out:
        json.dump(data, out, ensure_ascii=False, indent=2)
    os.replace(out.name, path)


def valid_app(app):
    check(
        isinstance(app, str)
        and len(app) <= 150
        and re.fullmatch(r"com\.awspaas\.user\.apps\.[a-z][a-z0-9]*", app),
        "EXPECTED_INDEPENDENT_USER_APP",
    )
    reserved = "tools abstract assert boolean break byte case catch char class const continue default do double else enum extends final finally float for goto if implements import instanceof int interface long native new package private protected public return short static strictfp super switch synchronized this throw throws transient try void volatile while true false null".split()
    check(app.split(".")[-1] not in reserved, "INVALID_APP")
    return app


TEMPLATES = {
    "plan-roster": "责任子表动态派单与归集",
    "plan-rollup": "可配置总分总与持久归集",
    "annual-budget-durable": "可恢复年度预算总分总",
    "annual-budget": "年度预算总分总与信号汇聚",
    "contract-review": "合同并行审查与会签",
    "department-leader": "三级组织主管路由与规则复核",
    "dynamic-purchase": "采购人员字段派单和角色认领",
    "amount-tiers": "采购金额分级审批",
    "simple": "单表双人审批",
    "master-detail": "主子表双人审批，逐行校验金额",
}


LEADER_RESULTS = "buyer|regional|head|none|regional|buyer|buyer|buyer regional head"


def example(app, title, template="simple", limits=None, leader_policy=None, plan=None):
    check(
        leader_policy is None
        or (template == "department-leader" and leader_policy in ("local", "parent", "nearest")),
        "INVALID_LEADER_POLICY",
    )
    check(limits is None or template in ("amount-tiers", "dynamic-purchase"), "LIMITS_REQUIRE_TIERS")
    check(template in TEMPLATES, "UNKNOWN_TEMPLATE")
    check((template in ("plan-rollup", "plan-roster")) == (plan is not None), "PLAN_CONFIG_MISMATCH")
    name = "D" + hashlib.sha256(app.encode()).hexdigest()[:10].upper()
    if template in ("annual-budget", "annual-budget-durable", "plan-rollup", "plan-roster"):
        import budget_7

        spec = budget_7.template(app, title, name)
        if plan is not None:
            import plan_7

            plan_7.configure(spec, plan)
            case = spec["acceptance"]
            case["number"] = case["number"] + "-" + name
            if template == "plan-roster":
                import roster_7

                roster_7.configure(spec)
        if template in ("annual-budget-durable", "plan-rollup", "plan-roster"):
            spec["budgetDurable"] = True
            spec["models"]["reconcile"] = dict(
                type="BO",
                content=dict(
                    appId=app,
                    categoryName=title,
                    title=title + "归集任务",
                    name=name + "R",
                    fields=[
                        dict(name="PARENT_ID", title="父实例", type="TEXT"),
                        dict(name="IDEMPOTENCY_KEY", title="幂等键", type="TEXT"),
                        dict(name="STATE", title="状态", type="TEXT"),
                        dict(name="ATTEMPTS", title="尝试次数", type="NUMBER", length="18,0"),
                        dict(name="LAST_ERROR", title="最后错误", type="TEXT"),
                        dict(name="UPDATED_AT", title="更新时间", type="TEXT"),
                    ],
                ),
            )
        return spec
    fields = [
        dict(name="DOC_NO", title="单号", type="TEXT"),
        dict(name="AMOUNT", title="金额", type="NUMBER", length="18,2"),
    ]
    base = dict(appId=app, categoryName=title)
    spec = dict(
        appId=app,
        name=title,
        actors={"submitter": "submitter", "reviewer": "reviewer"},
        models={
            "bo": dict(type="BO", content=dict(**base, title=title + "主表", name=name, fields=fields)),
            "form": dict(
                type="FORM", content=dict(**base, title=title + "单", boName="${bo.name}", fields=fields)
            ),
            "process": dict(
                type="PROCESS",
                content=dict(
                    **base,
                    title=title + "审批",
                    formId="${form.id}",
                    tasks=[
                        dict(
                            title="申报",
                            route=dict(type="creator"),
                            formPermissions=dict(readonly=False),
                            executionListeners=[
                                dict(event="TASK_AFTER_COMPLETE", clazz=app + ".event." + EVENT)
                            ],
                        ),
                        dict(
                            title="复核",
                            route=dict(type="fixedUsers", users=["${reviewer.uid}"]),
                            formPermissions=dict(readonly=True),
                        ),
                    ],
                ),
            ),
            "ledger": dict(
                type="DW",
                content=dict(
                    title=title + "已办结台账",
                    processDefId="${process.id}",
                    columns=["DOC_NO", "AMOUNT"],
                    sumFields=["AMOUNT"],
                    normalEndOnly=True,
                    finishedOnly=True,
                ),
            ),
        },
        acceptance=dict(
            process="process",
            form="form",
            view="ledger",
            number=f"TEST-{name}-001",
            amount="123.45",
            comments=["核对金额，提交申请", "复核金额一致，同意"],
        ),
    )

    if template in ("master-detail", "amount-tiers", "dynamic-purchase"):
        detail = [
            dict(name="ITEM_NAME", title="项目", type="TEXT"),
            dict(name="COST", title="金额", type="NUMBER", length="18,2"),
        ]
        models = spec["models"]
        line = dict(type="BO", content=dict(**base, title=title + "明细", name=name + "L", fields=detail))
        spec["models"] = {"bo": models.pop("bo"), "line": line, **models}
        models["form"]["content"]["grids"] = [
            dict(boModelId="${line.id}", title=title + "明细", fields=detail)
        ]
        tasks = models["process"]["content"]["tasks"]
        tasks[0]["formPermissions"]["grids"] = [dict(boName="${line.name}", add=True, remove=True)]
        for task in tasks:
            task.setdefault("executionListeners", []).insert(
                0, dict(event="TASK_BEFORE_COMPLETE", clazz=app + ".event.ValidateLines")
            )
        spec["acceptance"]["lines"] = [
            dict(ITEM_NAME="交通费", COST="80.00"),
            dict(ITEM_NAME="材料费", COST="43.45"),
        ]
    if template in ("amount-tiers", "dynamic-purchase"):
        low, high = limits if limits is not None else (5000, 50000)
        check(type(low) is int and type(high) is int and 0 < low < high < 10 ** 10, "INVALID_LIMITS")
        freight = Decimal("100.00") if low > 100 else Decimal("0.01")
        submit, review = tasks

        def path(label, titles, **options):
            return dict(label=label, tasks=[dict(review, title=t) for t in titles], **options)

        def rule(op, value):
            return dict(boName="${bo.name}", field="AMOUNT", fieldTitle="金额", op=op, value=value)

        submit["branch"] = dict(
            type="exclusive",
            label="采购金额",
            paths=[
                path(f"不超过{low}元", ["小额部门审批"], condition=rule("<=", str(low))),
                path(f"超过{high}元", ["大额部门审批", "大额财务审批", "总经理审批"], condition=rule(">", str(high))),
                path(f"超过{low}至{high}元", ["部门审批", "财务审批"], default=True),
            ],
        )
        tasks.pop()
        base_number = spec["acceptance"]["number"]
        cases = []
        for i, (amount, route) in enumerate(
            [
                (f"{low}.00", ["申报", "小额部门审批"]),
                (f"{low}.01", ["申报", "部门审批", "财务审批"]),
                (f"{high}.00", ["申报", "部门审批", "财务审批"]),
                (f"{high}.01", ["申报", "大额部门审批", "大额财务审批", "总经理审批"]),
            ],
            1,
        ):
            cases.append(
                dict(
                    number=f"{base_number}-{i}",
                    amount=amount,
                    route=route,
                    lines=[
                        dict(ITEM_NAME="采购物资", COST=str(Decimal(amount) - freight)),
                        dict(ITEM_NAME="运输费", COST=str(freight)),
                    ],
                    comments=["提交采购申请"] + [t + "，同意" for t in route[1:]],
                )
            )
        spec["acceptance"] = dict(process="process", form="form", view="ledger", cases=cases)
    if template == "dynamic-purchase":
        field = dict(name="APPROVER", title="指定审核人", type="TEXT", length="128")
        spec["models"]["bo"]["content"]["fields"] = fields + [field]
        spec["models"]["form"]["content"]["fields"] = fields + [
            dict(field, addressPicker=dict(type="user"))
        ]
        for task in all_tasks(models["process"]["content"]):
            task["executionListeners"][0]["clazz"] = app + ".event.RoutePurchase"
            if task is not submit:
                task["route"] = (
                    dict(type="claimRole", roleId="${claim.id}")
                    if "财务" in task["title"]
                    else dict(type="formUser", field="APPROVER")
                )
        for i, row in enumerate(cases):
            row["starter"] = "reviewer" if i in (0, 2) else "submitter"
        spec["dynamicPurchase"] = True
    if leader_policy:
        spec["leaderPolicy"] = leader_policy
        field = dict(name="APPROVER", title="主管（由系统计算）", type="TEXT", length="128")
        spec["models"]["bo"]["content"]["fields"] = fields + [field]
        spec["models"]["form"]["content"]["fields"] = fields + [
            dict(field, addressPicker=dict(type="user"))
        ]
        tasks = spec["models"]["process"]["content"]["tasks"]
        tasks[1]["route"] = dict(type="formUser", field="APPROVER")
        tasks[1]["title"] = {"local": "本部门主管", "parent": "直属上级部门主管", "nearest": "逐级主管"}[leader_policy]
        for task in tasks:
            task.setdefault("executionListeners", []).insert(
                0, dict(event="TASK_BEFORE_COMPLETE", clazz=app + ".event.AssignLeader")
            )
    elif template == "department-leader":
        spec["leaderLab"] = True
        spec["models"]["leader"] = dict(
            type="PROCESS",
            content=dict(
                **base,
                title=title + "本部门主管审批",
                formId="${form.id}",
                tasks=[
                    dict(title="申请", route=dict(type="creator"), formPermissions=dict(readonly=False)),
                    dict(title="本部门主管", route=dict(type="deptLeader"), formPermissions=dict(readonly=True)),
                ],
            ),
        )
        spec["models"]["process"]["content"]["tasks"][0]["executionListeners"].insert(
            0, dict(event="TASK_BEFORE_COMPLETE", clazz=app + ".event.CheckLeaders")
        )
        spec["acceptance"]["comments"] = ["提交主管规则核验", "核对主管解析结果，同意"]
    if template == "contract-review":
        models = spec["models"]
        models["bo"]["content"]["fields"] = fields + [dict(name="VERDICT", title="会签结论", type="TEXT")]
        models["form"]["content"]["fields"] = fields + [
            dict(models["bo"]["content"]["fields"][-1], isDisplay=False)
        ]
        ledger = models["ledger"]["content"]
        ledger["columns"].append("VERDICT")
        proc = models["process"]["content"]
        start = proc["tasks"][0]

        def task(title, *roles, **extra):
            return dict(
                title=title,
                formPermissions=dict(readonly=True),
                route=dict(type="fixedUsers", users=["${" + role + ".uid}" for role in roles]),
                **extra,
            )

        a, b = "submitter", "reviewer"
        start["branch"] = dict(
            type="parallel",
            label="专业审查",
            paths=[
                dict(tasks=[task(title, role)]) for title, role in [("业务审查", a), ("财务审查", b), ("法务审查", a)]
            ],
        )
        menus = [
            dict(
                id="obj_" + uuid.uuid4().hex,
                actionName=label,
                actionType="",
                isDefault=i == 1,
                orderIndex=i,
                validateForm=True,
                isValidateForm=True,
                defaultMsg="",
                msgRequired=1,
                targetDefId="",
                tooltip="",
                remindClazz="",
                remindType="",
                iconColor="",
                compensateSQL="",
                **{"default": i == 1},
            )
            for i, label in enumerate(["同意", "不同意"], 1)
        ]
        vote = task(
            "合同会签", a, b, sign="parallel", collaboration=dict(manageParticipants=True), commentModels=menus
        )
        count = task(
            "核对票决",
            b,
            executionListeners=[dict(event="TASK_BEFORE_COMPLETE", clazz=app + ".event.ContractVote")],
        )
        count["branch"] = dict(
            type="exclusive",
            label="会签结论",
            paths=[
                dict(
                    label="全员同意",
                    condition=dict(
                        boName="${bo.name}", field="VERDICT", fieldTitle="会签结论", op="=", value="APPROVED"
                    ),
                    tasks=[task("任选一人归档", a, b, sign="parallel", completionCondition=0.5)],
                ),
                dict(label="需修订", default=True, tasks=[task("修订登记", a)]),
            ],
        )
        proc["tasks"] = [start, vote, count]
        spec["contractReview"] = True
        spec["acceptance"] = dict(
            process="process", form="form", view="ledger", number=spec["acceptance"]["number"]
        )
    return spec


def initialize(folder, app, title, template="simple", limits=None, leader_policy=None, plan=None):
    valid_app(app)
    check(title and 0 < len(title.strip()) <= 30 and title.isprintable(), "INVALID_TITLE")
    spec = example(app, title, template, limits, leader_policy, plan)
    folder.mkdir(parents=True, exist_ok=False)
    store(folder / "delivery.json", spec)
    templates = f.ROOT / "delivery/templates"
    java = folder / "src/main/java" / app.replace(".", "/")
    for name in ("event", "controller", "job", "atform", "service"):
        (java / name).mkdir(parents=True)
    files = [
        ("build.gradle.in", "build.gradle"),
        ("settings.gradle.in", "settings.gradle"),
        ("SubmissionEvent.java.in", java / "event" / f"{EVENT}.java"),
        ("verify.py.in", "verify.py"),
        ("README.md.in", "README.md"),
        ("ignore.in", ".gitignore"),
    ]
    if template in ("master-detail", "amount-tiers", "dynamic-purchase"):
        files.append(("ValidateLines.java.in", java / "event/ValidateLines.java"))
    if template == "dynamic-purchase":
        files.append(("RoutePurchase.java.in", java / "event/RoutePurchase.java"))
    if leader_policy:
        files.append(("AssignLeader.java.in", java / "event/AssignLeader.java"))
    elif template == "department-leader":
        files.append(("CheckLeaders.java.in", java / "event/CheckLeaders.java"))
    if template == "contract-review":
        files.append(("ContractVote.java.in", java / "event/ContractVote.java"))
    if template in ("annual-budget", "annual-budget-durable", "plan-rollup", "plan-roster"):
        files = [pair for pair in files if pair[0] != "SubmissionEvent.java.in"]
        for cls in ("ValidateBudget", "Dispatch", "ChildEnded", "BudgetRollup"):
            files.append(
                (
                    cls + ".java.in",
                    java / ("service" if cls == "BudgetRollup" else "event") / (cls + ".java"),
                )
            )
    if template in ("annual-budget-durable", "plan-rollup", "plan-roster"):
        files.append(("BudgetStatus.java.in", java / "controller/BudgetStatus.java"))
        files.append(("BudgetRepair.java.in", java / "service/BudgetRepair.java"))
        files.append(("RepairController.java.in", java / "controller/RepairController.java"))
    if spec.get("roster"):
        files.append(("PlanRoster.java.in", java / "service/PlanRoster.java"))
    for filename, output in files:
        text = (templates / filename).read_text(encoding="utf8").replace("@APP@", app)
        if plan is not None and filename == "BudgetRollup.java.in":
            text = text.replace("子预算", "子计划").replace("预算", "计划").replace("金额", "数值").replace("科目", "项目")
        if spec.get("roster"):
            import roster_7

            text = roster_7.java_source(filename, text)
        (folder / output).write_text(text, encoding="utf8")
    return {"status": "CREATED_LOCAL", "appId": app}


def expand(value, bindings):
    if isinstance(value, str) and "@ROSTER_TABLE@" in value:
        table = bindings.get("roster.name", "")
        check(re.fullmatch("BO_EU_[A-Z0-9_]+", table), "BAD_ROSTER_TABLE")
        return value.replace("@ROSTER_TABLE@", table)
    if isinstance(value, dict):
        return {k: expand(v, bindings) for k, v in value.items()}
    if isinstance(value, list):
        return [expand(v, bindings) for v in value]
    if isinstance(value, str) and "${" in value:
        match = re.fullmatch(r"\$\{([A-Za-z][A-Za-z0-9_]*\.(?:id|uid|name))\}", value)
        check(match and match[1] in bindings, "UNRESOLVED_BINDING")
        return bindings[match[1]]
    return value


def require_one(rows, key, value):
    found = [row for row in rows if row.get(key) == value]
    check(len(found) == 1 and found[0].get("id"), "GROUP_NOT_UNIQUE_OR_MISSING")
    return found[0]["id"]


class ManagementClient(AwsGatewayClient):
    def __init__(self, instance, sid):
        self.instance = instance
        super().__init__(GatewaySettings(f.LOCAL, sid=sid, timeout_seconds=320), trust_env=False)

    async def _send_cmd_form(self, form):
        guard(self.instance)
        return await super()._send_cmd_form(form)


async def groups(client, category):
    teams = (await client._request_cmd("CONSOLE_ADMIN_AMC_GET_DEV_TEAM_BY_UID", {}))["teams"]
    result = [dict(id=t["id"], name=t["name"]) for t in teams if t.get("valid") is True]
    rows = []
    for page in range(1, 21):
        batch = await client._request_cmd(
            "CONSOLE_N_SEC_GROUP_JSON_DATA", dict(categoryName=category, start=str(page), limit="100")
        )
        rows.extend(batch["data"])
        if len(rows) == int(batch["totalRecords"]):
            break
        check(batch["data"] and len(rows) < int(batch["totalRecords"]), "INCOMPLETE_GROUPS")
    check(len(rows) == int(batch["totalRecords"]), "INCOMPLETE_GROUPS")
    if not category:
        return dict(teams=result, categories=[r["categoryName"] for r in rows])
    eligible = [
        dict(id=r["id"], name=r["groupName"])
        for r in rows
        if r.get("isUse") is True and not r.get("isUnderReview")
    ]
    check(len({x["id"] for x in eligible}) == len(eligible), "DUPLICATE_GROUP")
    return dict(teams=result, groups=eligible)


@asynccontextmanager
async def connection(instance, role):
    guard(instance)
    if role == "admin":
        sid = await f.item_for(instance).sign_in()
        client = ManagementClient(instance, sid)
    elif role == "model":
        client = InstanceInspect(instance, profile="modeling")
    else:
        client = Ordinary(instance, role)
    try:
        catalog = {d.action_code: d for d in (await client.fetch_capabilities()).capabilities}

        async def call(code, **args):
            guard(instance)
            if role == "admin":
                check(
                    code
                    in (
                        "org.bootstrap",
                        "org.user.create",
                        "org.department.create",
                        "app.get",
                        "app.create",
                        "app.package.upload",
                        "app.upgrade",
                        "process.start.grant",
                        "diagnostic.process.snapshot",
                    ),
                    "ADMIN_SCOPE",
                )
            d = catalog[code]
            validate(args, d.input_schema)
            return await client.execute(action_code=code, version=d.version, arguments=args)

        yield call, client
    finally:
        await client.close()


async def inventory(call, app):
    out = {}
    for kind in TYPES:
        r = await call("model.list", appId=app, modelType=kind)
        check(
            len(r["models"]) == r["count"] and all(i["appId"] == app for i in r["models"]),
            "INCOMPLETE_MODELS",
        )
        out[kind] = {i["modelId"]: i for i in r["models"]}
    return out


def all_tasks(spec):
    for task in spec.get("tasks", []):
        yield task
        for path in task.get("branch", {}).get("paths", []):
            yield from all_tasks(path)


def listeners(spec):
    def collect(node):
        return {(i["event"], i["clazz"]) for i in node.get("executionListeners", [])}

    result = {("process", *v) for v in collect(spec)}
    for task in all_tasks(spec):
        result.update((task["title"], *v) for v in collect(task))
    return result


def live_events(proc):
    result = {("process", i["event"], i["clazz"]) for i in proc["processEvents"]}
    for node in proc["nodes"]:
        result.update((node["title"], i["event"], i["clazz"]) for i in node["events"])
    return result


def fixture_lines(case):
    lines = case.get("lines")
    check(isinstance(lines, list) and 1 <= len(lines) <= 20, "INVALID_LINES")
    rows = []
    for line in lines:
        check(isinstance(line, dict) and set(line) == {"ITEM_NAME", "COST"}, "INVALID_LINE")
        name, cost = line["ITEM_NAME"], line["COST"]
        check(
            isinstance(name, str)
            and name == name.strip()
            and 0 < len(name) <= 50
            and name.isprintable()
            and isinstance(cost, str)
            and re.fullmatch(r"[0-9]{1,10}(?:\.[0-9]{1,2})?", cost)
            and Decimal(cost) > 0,
            "INVALID_LINE",
        )
        rows.append((name, Decimal(cost)))
    check(sum(v for _, v in rows) == Decimal(case["amount"]), "LINE_TOTAL_MISMATCH")
    return sorted(rows)


async def grid_check(call, args, expected, readonly):
    grid = await call("form.grid.list", **args)
    check(
        grid["canAdd"] == grid["canRemove"] == (not readonly)
        and all(grid["editable"].get(k) == (not readonly) for k in ("ITEM_NAME", "COST")),
        "GRID_ACCESS_MISMATCH",
    )
    rows = grid["items"]
    check(
        grid["total"] == len(rows) == len(expected)
        and all(r["editable"] == r["removable"] == (not readonly) for r in rows),
        "GRID_ROWS_MISMATCH",
    )
    actual = sorted((r["values"]["ITEM_NAME"], Decimal(str(r["values"]["COST"]))) for r in rows)
    check(actual == expected, "GRID_VALUES_MISMATCH")


async def fill_grid(call, args, lines):
    await grid_check(call, args, [], False)
    temp = await call("form.grid.save", **args, values=dict(ITEM_NAME="验收临时行", COST=1))
    check(temp["created"] and temp["saved"], "TEMP_ROW_NOT_CREATED")
    row = dict(**args, rowId=temp["rowId"], revision=temp["revision"])
    changed = await call("form.grid.save", **row, values=dict(COST=2))
    check(
        changed["saved"] and changed["rowId"] == row["rowId"] and changed["revision"] != row["revision"],
        "TEMP_ROW_NOT_UPDATED",
    )
    try:
        await call("form.grid.save", **row, values=dict(COST=3))
    except AwsGatewayError as exc:
        if exc.error_code != "STALE_REVISION":
            raise
    else:
        raise f.Stop("STALE_WRITE_ACCEPTED")
    await grid_check(call, args, [("验收临时行", Decimal(2))], False)
    row["revision"] = changed["revision"]
    removed = await call("form.grid.remove", **row, confirm="REMOVE_ROW")
    check(removed["removed"] and removed["rowId"] == row["rowId"], "TEMP_ROW_NOT_REMOVED")
    await grid_check(call, args, [], False)
    for name, cost in lines:
        result = await call("form.grid.save", **args, values=dict(ITEM_NAME=name, COST=float(cost)))
        check(result["created"] and result["saved"], "LINE_NOT_CREATED")
    await grid_check(call, args, lines, False)


def drift(state, current, sections):
    before = state["baseline"]
    result = {}
    for key in sorted(set(before) | set(current)):
        if before.get(key) != current.get(key):
            previous = state.get("processSections", {}).get(key, {})
            result[key] = [k for k, v in previous.items() if sections.get(key, {}).get(k) != v] or [
                "checksum"
            ]
    return result


def fixtures(case, detail, human):
    batch = "cases" in case
    cases = case.get("cases", [case])
    check(isinstance(cases, list) and 1 <= len(cases) <= 10, "INVALID_CASES")
    names = [node["title"] for node in human]
    check(len(set(names)) == len(names), "AMBIGUOUS_NODES")
    numbers = set()
    covered = set()
    for row in cases:
        number = row["number"]
        amount = Decimal(row["amount"])
        check(
            re.fullmatch("[A-Za-z0-9_-]{1,40}", number)
            and number not in numbers
            and amount.is_finite()
            and 0 < amount < 10 ** 10
            and amount.as_tuple().exponent >= -2,
            "INVALID_FIXTURE",
        )
        numbers.add(number)
        check(detail == ("lines" in row), "MISSING_DETAIL_CONFIG")
        if detail:
            fixture_lines(row)
        route = row["route"] if batch else names
        check(
            isinstance(route, list)
            and 2 <= len(route) <= 4
            and len(set(route)) == len(route)
            and set(route) <= set(names)
            and (not batch or route[0] == "申报"),
            "INVALID_ROUTE",
        )
        covered.update(route)
        check(
            len(row["comments"]) == len(route)
            and all(isinstance(v, str) and v.strip() for v in row["comments"]),
            "INVALID_COMMENTS",
        )
    check(covered == set(names), "UNCOVERED_NODE")
    return cases


def check_history(history, nodes, comments):
    # The platform returns this user's completed tasks in reverse end-time order.
    tasks = list(reversed(history["myTaskHistory"]))
    check(not history["myTaskHistoryTruncated"] and len(tasks) == len(nodes), "INCOMPLETE_HISTORY")
    for task, node in zip(tasks, nodes):
        check(
            task["controlState"] == "complete"
            and task["endTime"]
            and task["activityDefinitionId"] == node["id"]
            and comments.get(node["title"]) == task["taskInstanceId"],
            "ROUTE_HISTORY_MISMATCH",
        )


def check_ledger(report, expected):
    items = report["items"]
    check(
        report["total"] == len(items) == len(expected)
        and {v["DOC_NO"]: Decimal(str(v["AMOUNT"])) for v in items} == expected,
        "LEDGER_MISMATCH",
    )
    if expected:
        check(
            all(
                Decimal(str(report["totals"]["AMOUNT"][k])) == sum(expected.values())
                for k in ["sum", "total"]
            ),
            "LEDGER_TOTAL_MISMATCH",
        )


def check_dynamic_routes(spec, nodes, table, role):
    expected = {t["title"]: t["route"] for t in all_tasks(spec)}
    check(len(expected) == len(nodes), "ROUTE_COUNT_MISMATCH")
    for node in nodes:
        requested = expected.get(node["title"], {})
        route = node["route"]
        kind = route["type"]
        check(
            kind == requested.get("type") and kind in ("creator", "formUser", "claimRole"),
            "ROUTE_TYPE_MISMATCH",
        )
        if kind == "formUser":
            check(route.get("formFormSet") == table + ".APPROVER", "WRONG_PERSON_FIELD")
        if kind == "claimRole":
            check(route.get("claimRoleId") == role, "WRONG_CLAIM_ROLE")


async def shared_claim(project, sub, rev, iid, node, st):
    check(
        len(st["tasks"]) == st["activeTaskCount"] == 1
        and st["tasks"][0]["activityDefinitionId"] == node["id"],
        "CLAIM_NODE_MISMATCH",
    )
    tid = st["tasks"][0]["taskInstanceId"]
    for call in (sub, rev):
        data = await call("task.list.mine", processInstanceId=iid, includeClaimable=True)
        check(data["total"] == len(data["items"]) == 1, "CLAIM_CANDIDATE_MISSING")
        task = data["items"][0]
        check(
            task["taskInstanceId"] == tid
            and task["activityDefinitionId"] == node["id"]
            and task["claimable"]
            and task["claimType"] == 2
            and task["claimResourceId"] == project.state["claimRole"],
            "CLAIM_MISMATCH",
        )
    project.begin("task.claim")
    result = await rev("task.claim", taskInstanceId=tid, operation="claim")
    check(
        result["verified"]
        and result["taskInstanceId"] == tid
        and result["processInstanceId"] == iid
        and result["operation"] == "claim",
        "CLAIM_UNCONFIRMED",
    )
    check(
        (await sub("task.list.mine", processInstanceId=iid, includeClaimable=True))["total"] == 0,
        "CLAIM_STILL_SHARED",
    )
    project.finish()


class Project:
    def __init__(self, folder, instance):
        self.folder = folder
        self.instance = instance
        self.spec = read(folder / "delivery.json")
        self.app = valid_app(self.spec["appId"])
        self.key = f.item_for(instance).name
        self.install = instance[0] / "apps/install" / self.app
        self.work = folder / ".delivery" / self.key
        self.file = self.work / "state.json"
        self.state = read(self.file) if self.file.exists() else {}
        if self.state:
            check(self.state["appId"] == self.app and self.state["instance"] == self.key, "WRONG_PROJECT")
        else:
            self.state = dict(appId=self.app, instance=self.key, models={})

    def begin(self, stage):
        check(not self.state.get("pending"), "READ_BACK_BEFORE_RETRY")
        self.state["pending"] = stage
        store(self.file, self.state)

    def finish(self, **updates):
        self.state.update(updates)
        self.state.pop("pending", None)
        store(self.file, self.state)

    def users(self):
        accounts = read(DEFAULT)["instances"][self.key]["accounts"]
        mapping = self.spec["actors"]
        check(
            set(mapping) == {"submitter", "reviewer"} and not set(mapping.values()) & {"admin", "model"},
            "WRONG_ACTORS",
        )
        for alias in mapping.values():
            service(self.instance, alias)
        users = {role: accounts[alias]["uid"] for role, alias in mapping.items()}
        check(
            all(re.fullmatch("[A-Za-z0-9_.-]{1,80}", v) and v.lower() != "admin" for v in users.values())
            and len({v.lower() for v in users.values()}) == 2,
            "WRONG_ACTORS",
        )
        return users

    def bindings(self):
        result = {k + ".uid": v for k, v in self.users().items()}
        if self.spec.get("dynamicPurchase"):
            role = self.state.get("claimRole")
            check(
                isinstance(role, str) and re.fullmatch("[A-Za-z0-9_-]{1,128}", role), "EXPECTED_CLAIM_ROLE"
            )
            result["claim.id"] = role
        for name, row in self.state["models"].items():
            result[name + ".id"] = row["id"]
            if row.get("name"):
                result[name + ".name"] = row["name"]
        return result

    async def create(self, call, client, team):
        details = await call("app.get", appId=self.app)
        if self.state.get("created"):
            check(
                details["installed"] and details["active"] and details["name"] == self.spec["name"],
                "APP_DRIFT",
            )
            return {"status": "EXISTS_VERIFIED"}
        check(not details["installed"] and not os.path.lexists(self.install), "APP_ALREADY_EXISTS")
        teams = (await groups(client, ""))["teams"]
        team_id = (
            require_one(teams, "id", team)
            if team
            else require_one(teams, "id", teams[0]["id"])
            if len(teams) == 1
            else None
        )
        check(team_id, "SELECT_TEAM_ID")
        self.begin("app.create")
        r = await call("app.create", appId=self.app, name=self.spec["name"], developerTeamId=team_id)
        check(r["verified"] and r["active"] and r["created"], "CREATE_UNCONFIRMED")
        if self.spec.get("leaderPolicy"):
            self.state["leaderPolicy"] = self.spec["leaderPolicy"]
        self.finish(created=True, build=int(r["buildNo"]))
        return dict(status="CREATED", build=self.state["build"])

    async def hierarchy(self, call):
        check(self.spec.get("leaderLab") and self.state.get("created"), "EXPECTED_LEADER_PROJECT")
        if self.state.get("hierarchy"):
            return dict(status="ALREADY_RECORDED", departments=4, accounts=5)
        check(not self.state.get("orgSeed"), "CHECK_PARTIAL_ORG")
        seed = uuid.uuid4().hex[:14]
        self.state["orgSeed"] = seed
        self.state["orgParts"] = {}
        parts = self.state["orgParts"]
        common = dict(companyName="主管测试" + seed, roleName="演练员" + seed)
        labels = {
            k: v + seed for k, v in [("root", "总部"), ("middle", "区域"), ("leaf", "采购组"), ("empty", "无主管组")]
        }
        self.begin("org.bootstrap:root")
        result = await call("org.bootstrap", **common, deptName=labels["root"], users=[])
        check(
            result.get("companyId")
            and result.get("deptId")
            and result.get("roleId")
            and not result.get("managers"),
            "ORG_ROOT_MISMATCH",
        )
        parts.update(company=result["companyId"], root=result["deptId"], role=result["roleId"])
        self.finish()
        for key, parent in [("middle", "root"), ("leaf", "middle"), ("empty", "middle")]:
            self.begin("org.department.create:" + key)
            r = await call(
                "org.department.create",
                companyId=parts["company"],
                deptName=labels[key],
                parentDeptId=parts[parent],
            )
            check(
                r["created"]
                and r["parentDeptId"] == parts[parent]
                and r["companyId"] == parts["company"]
                and r["deptName"] == labels[key],
                "ORG_TREE_MISMATCH",
            )
            parts[key] = r["deptId"]
            self.finish()
        for key, dept, title in [
            ("head", "root", "总部主管"),
            ("regional", "middle", "区域主管"),
            ("buyer", "leaf", "采购主管"),
            ("staff", "leaf", "采购员"),
            ("remote", "empty", "分组员工"),
        ]:
            uid = "hl" + seed + key
            self.begin("org.user.create:" + key)
            u = await call("org.user.create", uid=uid, name=title, deptId=parts[dept], roleId=parts["role"])
            check(
                u["created"]
                and u["uid"] == uid
                and u["deptId"] == parts[dept]
                and u["roleId"] == parts["role"],
                "ORG_USER_MISMATCH",
            )
            parts[key] = uid
            self.finish()
            if key in ("head", "regional", "buyer"):
                self.begin("org.bootstrap:manager:" + key)
                r = await call(
                    "org.bootstrap",
                    **common,
                    deptName=labels[dept],
                    users=[dict(uid=uid, name=title, manager=True)],
                )
                check(
                    r["companyId"] == parts["company"]
                    and r["deptId"] == parts[dept]
                    and r["roleId"] == parts["role"]
                    and r.get("managers") == [uid],
                    "ORG_MANAGER_MISMATCH",
                )
                self.finish()
        self.finish(hierarchy=True)
        return dict(status="ORG_CREATED", departments=4, accounts=5, managers=3)

    async def models(self, call):
        check(self.state.get("created"), "CREATE_PROJECT_APP_FIRST")
        if self.state.get("baseline"):
            check(set(self.state["models"]) == set(self.spec["models"]), "MODEL_SPEC_CHANGED")
            return await self.audit(call)
        await self.audit(call)
        for name, item in self.spec["models"].items():
            check(re.fullmatch("[A-Za-z][A-Za-z0-9_]*", name) and item["type"] in TYPES, "INVALID_MODEL")
            kind = item["type"]
            spec = expand(item["content"], self.bindings())
            check(spec.get("appId", self.app) == self.app, "CROSS_APP_MODEL")
            known = self.state["models"]
            if kind != "DW":
                check(spec.get("appId") == self.app, "CROSS_APP_MODEL")
            if kind == "FORM":
                check(
                    any(
                        row["type"] == "BO" and row["name"] == spec.get("boName") for row in known.values()
                    ),
                    "CROSS_APP_BO",
                )
                for grid in spec.get("grids", []):
                    check(
                        any(
                            row["type"] == "BO" and row["id"] == grid.get("boModelId")
                            for row in known.values()
                        ),
                        "CROSS_APP_BO",
                    )
            if kind == "PROCESS":
                for _, _, clazz in listeners(spec):
                    check(clazz.startswith(self.app + ".event."), "FOREIGN_HANDLER")
                for node in [spec, *all_tasks(spec)]:
                    if node.get("formId"):
                        check(
                            any(v["id"] == node["formId"] and v["type"] == "FORM" for v in known.values()),
                            "CROSS_APP_FORM",
                        )
            if kind == "DW":
                for field, ty in [("formId", "FORM"), ("processDefId", "PROCESS")]:
                    if field in spec:
                        check(
                            any(v["id"] == spec[field] and v["type"] == ty for v in known.values()),
                            "CROSS_APP_SOURCE",
                        )
            signature = hashlib.sha256(json.dumps(spec, sort_keys=True).encode()).hexdigest()
            if name in known:
                check(
                    known[name]["spec"] == signature and known[name]["type"] == kind, "MODEL_SPEC_CHANGED"
                )
                continue
            payload = dict(modelType=kind, operation="CREATE", mode="DRAFT", desiredContent=spec)
            if kind != "DW":
                payload["modelId"] = "obj_" + uuid.uuid4().hex if kind == "PROCESS" else str(uuid.uuid4())
            self.begin("model.plan:" + name)
            plan = await call("model.plan", **payload)
            self.state["planId"] = plan["planId"]
            store(self.file, self.state)
            checked = await call("model.validate", planId=plan["planId"])
            check(
                checked["status"] == "VALIDATED" and not checked["errors"] and plan.get("applySupported"),
                "INVALID_PLAN",
            )
            req = {"planId": plan["planId"]}
            if plan.get("confirmToken"):
                req["confirmToken"] = plan["confirmToken"]
            saved = await call("model.apply", **req)
            check(saved.get("saved") and saved.get("modelId"), "MODEL_NOT_CONFIRMED")
            mid = saved["modelId"]
            result = await call("model.discover", modelType=kind, modelId=mid)
            entry = dict(
                id=mid, type=kind, spec=signature, name=result["modelName"], checksum=result["checksum"]
            )
            if kind == "BO":
                entry["name"] = result["content"]["name"]
            if kind == "PROCESS":
                proc = await call("process.describe", processDefId=mid)
                check(
                    proc["appId"] == self.app
                    and not proc["issues"]
                    and live_events(proc) == listeners(spec),
                    "EVENT_BINDING_MISMATCH",
                )
                entry["events"] = sorted({x[2] for x in listeners(spec)})
            known[name] = entry
            self.finish()
        report = await self.audit(call)
        # Designer saves can legitimately update the BO before the whole model set is ready.
        if not self.state.get("baseline"):
            sections = {}
            details = {}
            baseline = await self.snapshot(call, sections, details)
            self.finish(baseline=baseline, processSections=sections, processFingerprints=details)
        return report

    async def snapshot(self, call, sections, details=None):
        checksums = {}
        for key, entry in self.state["models"].items():
            result = await call("model.discover", modelType=entry["type"], modelId=entry["id"])
            checksums[key] = result["checksum"]
            if entry["type"] == "PROCESS":
                if details is not None:
                    details[key] = process_drift.fingerprint(result["content"])
                sections[key] = {
                    name: hashlib.sha256(
                        json.dumps(result["content"].get(name), ensure_ascii=False).encode()
                    ).hexdigest()
                    for name in ("processName", "processProperties", "processDocument", "elements", "page")
                }
        return checksums

    async def audit(self, call, *, record_only=False):
        check(self.state.get("leaderPolicy") == self.spec.get("leaderPolicy"), "LEADER_POLICY_CHANGED")
        live = await inventory(call, self.app)
        if not self.state.get("pending"):
            for kind in TYPES:
                expected = {v["id"] for v in self.state["models"].values() if v["type"] == kind}
                check(set(live[kind]) == expected, "UNMANAGED_MODELS")
        for key, entry in self.state["models"].items():
            kind = entry["type"]
            mid = entry["id"]
            check(mid in live[kind], "MISSING_MODEL")
            expected = expand(self.spec["models"][key]["content"], self.bindings())
            check(
                hashlib.sha256(json.dumps(expected, sort_keys=True).encode()).hexdigest() == entry["spec"],
                "MODEL_SPEC_CHANGED",
            )
            if kind == "PROCESS":
                proc = await call("process.describe", processDefId=mid)
                check(proc["appId"] == self.app and not proc["issues"], "PROCESS_DRIFT")
                check(
                    live_events(proc)
                    == listeners(expand(self.spec["models"][key]["content"], self.bindings())),
                    "EVENT_BINDING_MISMATCH",
                )
        if self.state.get("baseline"):
            sections = {}
            details = {}
            current = await self.snapshot(call, sections, details)
            differences = drift(self.state, current, sections)
            if differences:
                for key in differences.keys() & details.keys():
                    before = self.state.get("processFingerprints", {}).get(key)
                    differences[key].extend(process_drift.explain(before, details[key]))
                if (
                    record_only
                    and set(differences) == {"process"}
                    and self.state["models"]["process"]["type"] == "PROCESS"
                ):
                    return dict(status="MODEL_DRIFT", differences=differences)
                raise f.Stop("MODEL_DRIFT " + json.dumps(differences))
        return dict(
            status="CHECKED", models={k: len(v) for k, v in live.items()}, pending=self.state.get("pending")
        )

    def java_bindings(self):
        values = self.bindings()
        if self.spec.get("leaderLab"):
            check(self.state.get("hierarchy"), "PREPARE_HIERARCHY_FIRST")
            for key in (
                "company",
                "root",
                "middle",
                "leaf",
                "empty",
                "role",
                "head",
                "regional",
                "buyer",
                "staff",
                "remote",
            ):
                values[key + ".id"] = self.state["orgParts"][key]
        keys = {k for k in values if k.endswith((".id", ".uid"))}
        if self.spec.get("leaderPolicy"):
            policy = self.spec["leaderPolicy"]
            check(
                policy in ("local", "parent", "nearest")
                and re.fullmatch("BO_EU_[A-Z0-9_]+", values.get("bo.name", "")),
                "INVALID_LEADER_POLICY",
            )
            values["leader.policy"] = policy
            keys.update(["bo.name", "leader.policy"])
        if self.spec.get("roster"):
            check(re.fullmatch("BO_EU_[A-Z0-9_]+", values.get("roster.name", "")), "BAD_ROSTER_TABLE")
            keys.add("roster.name")
        if self.spec.get("budgetDurable"):
            check(
                re.fullmatch("BO_EU_[A-Z0-9_]+", values.get("reconcile.name", "")), "BAD_RECONCILE_BINDING"
            )
            keys.add("reconcile.name")
        if self.spec.get("budget"):
            check(re.fullmatch("BO_EU_[A-Z0-9_]+", values.get("dept.name", "")), "BAD_TABLE_BINDING")
            keys.add("dept.name")
            values["budget.signal"] = self.spec["models"]["process"]["content"]["tasks"][1]["signalWait"][
                "name"
            ]
            keys.add("budget.signal")
        if self.spec.get("contractReview"):
            check(re.fullmatch("BO_EU_[A-Z0-9_]+", values.get("bo.name", "")), "BAD_TABLE_BINDING")
            keys.add("bo.name")
        if "line" in self.spec["models"]:
            for key in ("bo.name", "line.name"):
                check(re.fullmatch("BO_EU_[A-Z0-9_]+", values.get(key, "")), "BAD_TABLE_BINDING")
                keys.add(key)
        return {k: values[k] for k in keys}

    def build(self, gradle):
        check(self.state.get("baseline"), "RUN_MODELS_FIRST")
        check(
            set(self.state["models"]) == set(self.spec["models"]) and self.state["models"],
            "INCOMPLETE_BINDINGS",
        )
        values = self.java_bindings()
        check(
            all(re.fullmatch(r"[A-Za-z0-9_.-]{1,180}", v) for k, v in values.items()), "BAD_BINDING",
        )
        config = self.folder / "src/main/resources/delivery.properties"
        config.parent.mkdir(parents=True, exist_ok=True)
        content = "".join(k + "=" + v + "\n" for k, v in sorted(values.items()))
        config.write_text(content, encoding="ascii")
        env = {
            "PATH": os.environ.get("PATH", ""),
            "HOME": str(Path.home()),
            "JAVA_HOME": str(self.instance[0] / "jdk17"),
            "AWS7_LIB": str(self.instance[0] / "bin/lib"),
        }
        subprocess.run(
            [gradle, "--offline", "clean", "jar"], env=env, cwd=self.folder, check=True, timeout=240
        )
        jar = self.folder / "build/libs" / (self.app + ".jar")
        with ZipFile(jar) as z:
            check(z.read("delivery.properties") == content.encode() and not z.testzip(), "CONFIG_MISMATCH")
            if self.spec.get("budgetDurable"):
                check(
                    self.app.replace(".", "/") + "/controller/BudgetStatus.class" in z.namelist(),
                    "MISSING_BUDGET_STATUS",
                )
            classes = [c for v in self.state["models"].values() for c in v.get("events", [])]
            for cls in classes:
                check(
                    cls.startswith(self.app + ".event.")
                    and cls.replace(".", "/") + ".class" in z.namelist(),
                    "MISSING_EVENT_CLASS",
                )
        self.finish(jar=hashlib.sha256(jar.read_bytes()).hexdigest())
        return dict(status="BUILT", listeners=len(classes), bindings=len(self.state["models"]))

    def bundle(self, folder, build):
        jar = self.folder / "build/libs" / (self.app + ".jar")
        check(
            not jar.is_symlink() and hashlib.sha256(jar.read_bytes()).hexdigest() == self.state["jar"],
            "JAR_CHANGED",
        )
        with ZipFile(jar) as z:
            pairs = dict(
                line.split("=", 1) for line in z.read("delivery.properties").decode("ascii").splitlines()
            )
            check(
                pairs == self.java_bindings(), "STALE_BINDINGS",
            )
        check(self.install.is_dir() and self.install.resolve() == self.install, "WRONG_INSTALL_DIR")
        assets = {}
        for p in self.install.rglob("*"):
            check(not p.is_symlink(), "UNEXPECTED_LINK")
            if not p.is_file():
                continue
            name = p.relative_to(self.install).as_posix()
            if name == "manifest.xml" or name == "lib/" + jar.name:
                continue
            if name.startswith("repository/") and re.search(r"_\d+\.xml$|\.check$", name):
                continue
            check(
                re.fullmatch(r"repository/(bo|form|dw|process)/_?[\w-]+/[\w-]+\.(xml|draw|bpmn|png)", name)
                or re.fullmatch(r"template/form/[^/]+\.htm", name),
                "UNMANAGED_ASSET",
            )
            assets[name] = p.read_bytes()
        xml = (self.install / "manifest.xml").read_bytes()
        doc = ET.fromstring(xml)
        check(
            doc.findtext("{*}name") == self.spec["name"]
            and doc.findtext("{*}version") == "1.0"
            and doc.findtext("{*}buildNo") == str(build)
            and doc.find("{*}installDate") is not None,
            "MANIFEST_DRIFT",
        )
        changed, n = re.subn(rb"<buildNo>\d+</buildNo>", f"<buildNo>{build+1}</buildNo>".encode(), xml)
        check(n == 1, "INVALID_BUILD")
        folder.mkdir(mode=0o700, exist_ok=False)
        shutil.copytree(self.install, folder / "before")
        package = folder / (self.app + ".app")
        with ZipFile(package, "w", compression=ZIP_DEFLATED) as z:
            z.writestr("manifest.xml", changed)
            z.write(jar, "lib/" + jar.name)
            for name, body in assets.items():
                z.writestr(name, body)
        return prepare_upload(self.app, package, "UPGRADE")

    async def deploy(self, call):
        check(
            self.state.get("created") and self.state.get("jar") and self.state.get("baseline"),
            "BUILD_FIRST",
        )
        build = self.state["build"]
        current = await call("app.get", appId=self.app)
        check(
            current["active"]
            and current["installed"]
            and int(current["buildNo"]) == build
            and current["name"] == self.spec["name"],
            "APP_DRIFT",
        )
        remote = self.install / "lib" / (self.app + ".jar")
        check(not remote.is_symlink(), "UNEXPECTED_LINK")
        if remote.exists():
            digest = hashlib.sha256(remote.read_bytes()).hexdigest()
            check(digest == self.state.get("deployed"), "UNMANAGED_JAR")
            if digest == self.state["jar"]:
                return dict(status="ALREADY_DEPLOYED", build=build)
        else:
            check(not self.state.get("deployed"), "MISSING_JAR")
        upload = self.instance[0] / "apps/upload"
        check(
            not any(os.path.lexists(upload / (self.app + suffix)) for suffix in ("", ".app")),
            "STAGED_MEDIA_EXISTS",
        )
        package = self.bundle(self.work / f"build-{build+1}", build)
        self.begin("app.package.upload")
        result = await call("app.package.upload", **package)
        check(result["verified"] and result["sha256"] == package["sha256"], "UPLOAD_UNCONFIRMED")
        staged = upload / (self.app + ".app")
        check(
            not staged.is_symlink()
            and hashlib.sha256(staged.read_bytes()).hexdigest() == package["sha256"],
            "STAGED_MEDIA_CHANGED",
        )
        self.state["pending"] = "app.upgrade"
        store(self.file, self.state)
        result = await call("app.upgrade", appId=self.app, sha256=package["sha256"], startAfter=True)
        current = await call("app.get", appId=self.app)
        check(
            result["verified"]
            and current["active"]
            and int(current["buildNo"]) == build + 1
            and hashlib.sha256(remote.read_bytes()).hexdigest() == self.state["jar"],
            "DEPLOY_UNCONFIRMED",
        )
        self.finish(build=build + 1, deployed=self.state["jar"])
        return dict(status="DEPLOYED", build=build + 1, backup="build-" + str(build + 1) + "/before")

    async def grant(self, call, client, category, name):
        check(self.state.get("deployed") and name and category, "EXPLICIT_GROUP_REQUIRED")
        check(
            self.state["models"][self.spec["acceptance"]["process"]]["type"] == "PROCESS", "WRONG_PROCESS"
        )
        gid = require_one((await groups(client, category))["groups"], "name", name)
        pid = self.state["models"][self.spec["acceptance"]["process"]]["id"]
        if self.spec.get("budget"):
            child = self.state["models"]["child"]["id"]
            if not self.state.get("childGrant"):
                self.begin("process.start.grant:child")
                r = await call(
                    "process.start.grant", appId=self.app, processDefId=child, securityGroupIds=[gid]
                )
                check(
                    r["granted"] and r["verified"] and r["securityGroupIds"] == [gid], "GRANT_UNCONFIRMED"
                )
                self.finish(childGrant=[child, gid])
            check(self.state["childGrant"] == [child, gid], "GRANT_CHANGED")
        if self.state.get("grant"):
            check(self.state["grant"] == [pid, gid], "GRANT_CHANGED")
            return dict(status="ALREADY_REQUESTED")
        self.begin("process.start.grant")
        result = await call("process.start.grant", appId=self.app, processDefId=pid, securityGroupIds=[gid])
        check(
            result["granted"] and result["verified"] and result["securityGroupIds"] == [gid],
            "GRANT_UNCONFIRMED",
        )
        self.finish(grant=[pid, gid])
        return dict(status="GRANTED", group=name)

    async def acceptance(self, write, *, record_only=False, participant=None):
        check(not (write and record_only), "READ_ONLY_ACTION")
        check(
            self.state.get("deployed") == self.state.get("jar") and self.state.get("grant"),
            "DEPLOY_AND_GRANT_FIRST",
        )
        case = self.spec["acceptance"]
        models = self.state["models"]
        dynamic = self.spec.get("dynamicPurchase", False)
        budget = self.spec.get("budget", False)
        check(not (budget and record_only), "STRICT_BUDGET_VERIFY_ONLY")
        contract = self.spec.get("contractReview", False)
        check(not participant or (contract and write), "CONTRACT_PARTICIPANT_ONLY")
        check(not (contract and record_only), "STRICT_CONTRACT_VERIFY_ONLY")
        batch = "cases" in case
        pid = models[case["process"]]["id"]
        fid = models[case["form"]]["id"]
        view = models[case["view"]]["id"]
        check(pid == self.state["grant"][0], "WRONG_PROCESS")
        users = self.users()
        actors = self.spec["actors"]
        async with connection(self.instance, "model") as (m, _):
            audit = await self.audit(m, record_only=record_only)
            graph = await m("process.describe", processDefId=pid)
            human = [n for n in graph["nodes"] if n["type"] == "userTask"]
            check(
                (budget or contract or batch or len(human) == 2)
                and not graph["issues"]
                and all([v["formId"] for v in n["forms"]] == [fid] for n in human),
                "UNEXPECTED_PROCESS",
            )
            check(
                (await m("model.discover", modelType="DW", modelId=view))["content"]["processGroupId"]
                == graph["processGroupId"],
                "WRONG_VIEW",
            )
            if self.spec.get("leaderLab"):
                other = await m("process.describe", processDefId=models["leader"]["id"])
                check(
                    [n["route"]["type"] for n in other["nodes"] if n["type"] == "userTask"]
                    == ["creator", "deptLeader"],
                    "NATIVE_LEADER_MISMATCH",
                )
            if self.spec.get("leaderPolicy"):
                check_dynamic_routes(
                    self.spec["models"]["process"]["content"], human, models["bo"]["name"], None
                )
            if budget:
                child_graph = await m("process.describe", processDefId=models["child"]["id"])
                child_view = await m("model.discover", modelType="DW", modelId=models["childLedger"]["id"])
                check(
                    child_view["content"]["processGroupId"] == child_graph["processGroupId"]
                    and all(
                        [v["formId"] for v in n["forms"]] == [models["childForm"]["id"]]
                        for n in child_graph["nodes"]
                        if n["type"] == "userTask"
                    ),
                    "WRONG_CHILD_MODELS",
                )
        cases = [] if contract or budget else fixtures(case, "line" in models, human)
        if dynamic:
            check(batch and all(row.get("starter") in actors for row in cases), "INVALID_STARTER")
            check_dynamic_routes(
                self.spec["models"]["process"]["content"],
                human,
                models["bo"]["name"],
                self.state["claimRole"],
            )
        async with connection(self.instance, actors["submitter"]) as (sub, _), connection(
            self.instance, actors["reviewer"]
        ) as (rev, _):
            for role, c in [("submitter", sub), ("reviewer", rev)]:
                identity = await c("process.start.check", processDefId=pid)
                check(identity["uid"] == users[role], "ACTOR_MISMATCH")
                if write and (role == "submitter" or dynamic):
                    check(identity["canStart"] and identity["versionMatched"], "START_DENIED")

            if budget:
                import budget_7

                if not write:
                    return await budget_7.run(self, False, graph, child_graph, sub, rev, None)
                async with connection(self.instance, "admin") as (diagnostic, _):
                    return await budget_7.run(self, True, graph, child_graph, sub, rev, diagnostic)
            if contract:
                import contract_7

                return await contract_7.run(self, write, graph, sub, rev, participant)
            channels = {"submitter": sub, "reviewer": rev}

            async def ledger():
                return await channels["submitter"]("dw.query", dwViewId=view)

            nodes = {n["title"]: n for n in human}
            completed = {}
            reports = []
            if batch:
                records = self.state.setdefault("records", {})
                check(set(records) <= set(row["number"] for row in cases), "CASE_SET_CHANGED")
            for case in cases:
                starter = case["starter"] if dynamic else "submitter"
                reviewer = "reviewer" if starter == "submitter" else "submitter"
                sub, rev = channels[starter], channels[reviewer]
                number = case["number"]
                amount = Decimal(case["amount"])
                lines = fixture_lines(case) if "line" in models else []
                record = records.setdefault(number, {}) if batch else self.state
                if batch:
                    human = [nodes[t] for t in case["route"]]
                if not record.get("iid"):
                    check(write, "NO_RECORDED_TEST")
                    check_ledger(await ledger(), completed)
                    self.begin("instance.start")
                    result = await sub(
                        "instance.start",
                        processDefId=pid,
                        businessKey=number,
                        **({"variables": {"DELIVERY_PICK": users[reviewer]}} if dynamic else {}),
                        title=self.spec["name"] + "-" + number,
                    )
                    check(
                        result["starter"] == users[starter] and result["versionMatched"],
                        "START_UNCONFIRMED",
                    )
                    record["iid"] = result["processInstanceId"]
                    self.finish()
                iid = record["iid"]

                async def state():
                    return await sub(
                        "process.status.get",
                        processInstanceId=iid,
                        includeComments=True,
                        includeMyTaskHistory=batch,
                        variableNames=(
                            [MARK, "DELIVERY_LINES", "DELIVERY_PICK", "DELIVERY_ASSIGNED"]
                            if dynamic
                            else [MARK, "DELIVERY_LINES"]
                            if lines
                            else [MARK, "LEADER_CHECKS"]
                            if self.spec.get("leaderLab")
                            else [MARK, "DELIVERY_ASSIGNED"]
                            if self.spec.get("leaderPolicy")
                            else [MARK]
                        ),
                    )

                async def inbox(c):
                    return (await c("task.list.mine", processInstanceId=iid))["items"]

                for index, c in enumerate([sub] + [rev] * (len(human) - 1)):
                    st = await state()
                    check(
                        st["processDefinitionId"] == pid
                        and st["businessKey"] == number
                        and not st["exception"],
                        "WRONG_INSTANCE",
                    )
                    if st["ended"]:
                        break
                    check(write, "TEST_IN_PROGRESS")
                    if st["commentCount"] > index:
                        continue
                    if index and self.spec.get("leaderLab"):
                        check(
                            st["variables"].get("LEADER_CHECKS") == LEADER_RESULTS, "LEADER_RULE_MISMATCH"
                        )
                    if index and self.spec.get("leaderPolicy"):
                        check(
                            st["variables"].get("DELIVERY_ASSIGNED") == users[reviewer],
                            "UNEXPECTED_MANAGER",
                        )
                    if dynamic and index:
                        check(
                            st["variables"].get("DELIVERY_ASSIGNED")
                            == st["variables"].get("DELIVERY_PICK")
                            == users[reviewer],
                            "PICK_MISMATCH",
                        )
                        if human[index]["route"]["type"] == "claimRole" and not await inbox(c):
                            check(st["commentCount"] == index, "UNEXPECTED_CLAIM_STAGE")
                            await shared_claim(self, sub, rev, iid, human[index], st)
                            st = await state()
                        check(
                            len(st["tasks"]) == 1 and st["tasks"][0]["target"] == users[reviewer],
                            "WRONG_RECIPIENT",
                        )
                    tasks = await inbox(c)
                    check(
                        len(tasks) == len(st["tasks"]) == st["activeTaskCount"] == 1
                        and st["commentCount"] == index
                        and tasks[0]["activityDefinitionId"] == human[index]["id"]
                        and not await inbox(sub if index else rev),
                        "TASK_MISMATCH",
                    )
                    tid = tasks[0]["taskInstanceId"]
                    check(tid == st["tasks"][0]["taskInstanceId"], "TASK_CHANGED")
                    form = await c("form.runtime.get", taskInstanceId=tid)
                    check(
                        form["formDefId"] == fid and form["readonly"] == bool(index), "FORM_ACCESS_MISMATCH"
                    )
                    if index == 0 and form["isCreate"]:
                        self.begin("form.runtime.save")
                        result = await c(
                            "form.runtime.save",
                            taskInstanceId=tid,
                            revision=form["revision"],
                            values={"DOC_NO": number, "AMOUNT": float(amount)},
                        )
                        check(result["saved"], "SAVE_UNCONFIRMED")
                        form = await c("form.runtime.get", taskInstanceId=tid)
                        self.finish()
                    check(
                        not form["isCreate"]
                        and form["values"]["DOC_NO"] == number
                        and Decimal(str(form["values"]["AMOUNT"])) == amount,
                        "VALUES_MISMATCH",
                    )
                    if lines:
                        bo = models["line"]["name"]
                        check(form["grids"] == [bo], "WRONG_GRID")
                        args = dict(taskInstanceId=tid, boName=bo)
                        if not index and not record.get("linesSaved"):
                            self.begin("detail.exercise")
                            await fill_grid(c, args, lines)
                            record["linesSaved"] = True
                            self.finish()
                        else:
                            await grid_check(c, args, lines, bool(index))
                        if index:
                            check(
                                st["variables"].get("DELIVERY_LINES") == f"{len(lines)}|{amount:.2f}",
                                "SUBMISSION_TOTAL_MISMATCH",
                            )
                    if index:
                        check(
                            st["variables"].get(MARK) == iid and not any(form["editable"].values()),
                            "EVENT_OR_PERMISSION_MISMATCH",
                        )
                    check_ledger(await ledger(), completed)
                    check(
                        [x["taskInstanceId"] for x in await inbox(c)] == [tid], "STALE_TASK",
                    )
                    self.begin("task.complete:" + str(index))
                    result = await c("task.complete", taskInstanceId=tid, comment=case["comments"][index])
                    check(result["processInstanceId"] == iid, "COMPLETE_UNCONFIRMED")
                    self.finish()
                final = await state()
                check(
                    final["ended"]
                    and final["controlState"] == "end"
                    and not final["exception"]
                    and not final["activeTaskCount"]
                    and not final["tasks"]
                    and not await inbox(sub)
                    and not await inbox(rev),
                    "NOT_FINISHED",
                )
                check(final["variables"].get(MARK) == iid, "EVENT_NOT_OBSERVED")
                expected = {
                    (node["title"], user, comment)
                    for node, user, comment in zip(
                        human, [users[starter]] + [users[reviewer]] * (len(human) - 1), case["comments"],
                    )
                }
                check(
                    final["commentCount"] == len(final["comments"]) == len(human)
                    and not final["commentsTruncated"]
                    and {(i["activityName"], i["createUser"], i["message"]) for i in final["comments"]}
                    == expected,
                    "COMMENTS_MISMATCH",
                )
                if dynamic:
                    check(
                        final["variables"].get("DELIVERY_ASSIGNED")
                        == final["variables"].get("DELIVERY_PICK")
                        == users[reviewer],
                        "FINAL_PICK_MISMATCH",
                    )
                if batch:
                    ids = {i["activityName"]: i["taskInstanceId"] for i in final["comments"]}
                    check_history(final, human[:1], ids)
                    history = await rev(
                        "process.status.get", processInstanceId=iid, includeMyTaskHistory=True
                    )
                    check_history(history, human[1:], ids)
                report = dict(
                    status="VERIFIED",
                    comments=len(human),
                    pending=0,
                    event=True,
                    amount=str(amount),
                    rows=1,
                )
                if lines:
                    check(
                        final["variables"].get("DELIVERY_LINES") == f"{len(lines)}|{amount:.2f}",
                        "FINAL_TOTAL_MISMATCH",
                    )
                    report["validatedLines"] = len(lines)
                if self.spec.get("leaderLab"):
                    check(final["variables"].get("LEADER_CHECKS") == LEADER_RESULTS, "LEADER_RULE_MISMATCH")
                    report.update(leaderChecks=8, nativeTaskVerified=False)
                if self.spec.get("leaderPolicy"):
                    check(
                        final["variables"].get("DELIVERY_ASSIGNED") == users[reviewer], "UNEXPECTED_MANAGER"
                    )
                completed[number] = amount
                if batch:
                    report["route"] = case["route"]
                reports.append(report)
            check_ledger(await ledger(), completed)
            if batch:
                report = dict(
                    status="VERIFIED",
                    rows=len(cases),
                    amount=str(sum(completed.values())),
                    comments=sum(r["comments"] for r in reports),
                    pending=0,
                    routes=[r["route"] for r in reports],
                )
            if dynamic:
                report["starters"] = [v["starter"] for v in cases]
                report["roleNodes"] = sum(
                    nodes[t]["route"]["type"] == "claimRole" for v in cases for t in v["route"]
                )
            if record_only:
                report.update(
                    status="RECORD_ONLY",
                    modelStatus=audit["status"],
                    differences=audit.get("differences", {}),
                )
            return report


async def execute(args):
    check(not args.participant or args.action == "exercise", "PARTICIPANT_ONLY_AT_EXERCISE")
    check(args.limits is None or args.action == "init", "LIMITS_ONLY_AT_INIT")
    check(args.claim_role is None or args.action == "create", "CLAIM_ROLE_ONLY_AT_CREATE")
    check(args.leader_policy is None or args.action == "init", "POLICY_ONLY_AT_INIT")
    check(args.plan is None or args.action == "init", "PLAN_ONLY_AT_INIT")
    if args.action == "templates":
        return TEMPLATES
    if args.action == "init":
        return initialize(
            args.project,
            args.app,
            args.name,
            args.template,
            args.limits,
            args.leader_policy,
            read(args.plan) if args.plan else None,
        )
    instance = f.target()
    f.select_build(instance[0])
    f.verify_files(instance[0], f.package())
    if args.action in ("groups", "inspect"):
        async with connection(instance, "admin" if args.action == "groups" else "model") as (call, client):
            if args.action == "groups":
                return await groups(client, args.category)
            data = await inventory(call, valid_app(args.app))
            return {k: len(v) for k, v in data.items()}
    folder = args.project.resolve()
    work = folder / ".delivery"
    check((folder / "delivery.json").is_file() and not work.is_symlink(), "EXPECTED_PROJECT")
    work.mkdir(parents=True, exist_ok=True)
    with (work / "lock").open("a") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        project = Project(folder, instance)
        check(not project.work.is_symlink(), "EXPECTED_PROJECT")
        if args.action in WRITES:
            check(args.apply and args.app == project.app, "REQUIRE_APPLY_AND_EXACT_APP")
            if args.action != "create":
                check(project.state.get("created"), "CREATE_PROJECT_APP_FIRST")
        if args.action != "audit":
            check(not project.state.get("pending"), "READ_BACK_BEFORE_RETRY")
        if args.action == "build":
            async with connection(instance, "model") as (reader, _):
                await project.audit(reader)
            return project.build(args.gradle)
        if args.action in ("exercise", "verify", "verify-record"):
            check(args.action != "verify-record" or not args.apply, "READ_ONLY_ACTION")
            return await project.acceptance(
                args.action == "exercise",
                record_only=args.action == "verify-record",
                participant=args.participant,
            )
        if args.action in ("models", "audit", "deploy", "grant"):
            async with connection(instance, "model") as (call, client):
                if args.action == "models":
                    return await project.models(call)
                report = await project.audit(call)
                if args.action == "audit":
                    return report
        async with connection(instance, "admin") as (call, client):
            if args.action == "hierarchy":
                return await project.hierarchy(call)
            if args.action == "create":
                check(
                    not args.claim_role or project.spec.get("dynamicPurchase"),
                    "CLAIM_ROLE_REQUIRES_DYNAMIC",
                )
                if project.spec.get("dynamicPurchase"):
                    check(
                        args.claim_role
                        and re.fullmatch("[A-Za-z0-9_-]{1,128}", args.claim_role)
                        and project.state.get("claimRole", args.claim_role) == args.claim_role,
                        "EXPECTED_CLAIM_ROLE",
                    )
                    project.state["claimRole"] = args.claim_role
                return await project.create(call, client, args.team)
            if args.action == "deploy":
                result = await project.deploy(call)
                async with connection(instance, "model") as (reader, _):
                    await project.audit(reader)
                return result
            if args.action == "grant":
                return await project.grant(call, client, args.category, args.group)


def main():
    os.umask(0o077)
    logging.disable(logging.CRITICAL)
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "action",
        choices=[
            "templates",
            "init",
            "groups",
            "inspect",
            "create",
            "hierarchy",
            "models",
            "audit",
            "build",
            "deploy",
            "grant",
            "exercise",
            "verify",
            "verify-record",
        ],
    )
    parser.add_argument("--project", type=Path, default=Path.cwd())
    parser.add_argument("--app")
    parser.add_argument("--name")
    parser.add_argument("--limits", type=int, nargs=2, metavar=("LOW", "HIGH"))
    parser.add_argument("--leader-policy", choices=["local", "parent", "nearest"])
    parser.add_argument("--plan", type=Path)
    parser.add_argument("--template", choices=TEMPLATES, default="simple")
    parser.add_argument("--team")
    parser.add_argument("--claim-role")
    parser.add_argument("--participant")
    parser.add_argument("--category", default="用户")
    parser.add_argument("--group")
    parser.add_argument("--gradle", default="gradle")
    parser.add_argument("--apply", action="store_true")
    try:
        report = asyncio.run(execute(parser.parse_args()))
    except f.Stop as exc:
        raise SystemExit(str(exc)) from None
    except Exception as exc:
        code = getattr(exc, "error_code", None)
        raise SystemExit(
            "CHECK_STATE " + (code if code and re.fullmatch("[A-Z_]+", code) else type(exc).__name__)
        ) from None
    print(json.dumps(report, ensure_ascii=False))


if __name__ == "__main__":
    main()
