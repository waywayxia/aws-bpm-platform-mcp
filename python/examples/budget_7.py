"""Annual budget fixture for a single-node 7.1GA development instance."""
from decimal import Decimal
import asyncio
import re
from first_install_7 import Stop

A, B = "submitter", "reviewer"


def require(ok, code):
    if not ok:
        raise Stop(code)


def template(app, title, name):
    signal = "PLAN_" + name + "_READY"
    models = {}

    def add(key, kind, label, **data):
        models[key] = dict(
            type=kind, content=dict(appId=app, categoryName=title, title=title + label, **data)
        )

    def fields(pairs):
        return [
            dict(name=k, title=v, type="NUMBER", length="18,2")
            if k in ("AMOUNT", "FINISHED_N", "COST")
            else dict(name=k, title=v, type="TEXT")
            for k, v in pairs
        ]

    common = [("PLAN_NO", "计划编号"), ("BUD_YEAR", "预算年度")]
    parent = fields(common + [("SCOPES", "责任清单"), ("FINISHED_N", "已完成数"), ("AMOUNT", "总预算")])
    dept = fields(
        common
        + [
            ("PARENT_ID", "总计划实例"),
            ("SCOPE_KEY", "范围编码"),
            ("DEPT_NAME", "预算部门"),
            ("AMOUNT", "部门预算"),
            ("APPROVER", "复核人"),
        ]
    )
    line = fields([("ITEM_NAME", "支出科目"), ("COST", "预算金额")])
    for key, suffix, label, cols in [
        ("bo", "P", "总计划", parent),
        ("dept", "D", "部门预算", dept),
        ("line", "L", "支出明细", line),
    ]:
        add(key, "BO", label, name=name + suffix, fields=cols)
    add("form", "FORM", "总计划单", boName="${bo.name}", fields=parent)
    add(
        "childForm",
        "FORM",
        "部门编制单",
        boName="${dept.name}",
        fields=dept[:-1] + [dict(dept[-1], addressPicker=dict(type="user"))],
        grids=[dict(boModelId="${line.id}", title="支出明细", fields=line)],
    )

    def event(code, cls):
        return dict(event=code, clazz=app + ".event." + cls)

    def task(label, ro, route=None, **options):
        return dict(
            title=label, formPermissions=dict(readonly=ro), route=route or dict(type="creator"), **options
        )

    validate = event("TASK_BEFORE_COMPLETE", "ValidateBudget")
    entry = task("部门编制", False, executionListeners=[validate])
    entry["formPermissions"]["grids"] = [dict(boName="${line.name}", add=True, remove=True)]
    add(
        "child",
        "PROCESS",
        "部门编制审批",
        formId="${childForm.id}",
        executionListeners=[event("PROCESS_AFTER_COMPLETE", "ChildEnded")],
        tasks=[
            entry,
            task("部门复核", True, dict(type="formUser", field="APPROVER"), returnAction=dict(name="退回重编")),
        ],
    )
    add(
        "process",
        "PROCESS",
        "集团预算计划",
        formId="${form.id}",
        tasks=[
            task("计划下发", False, executionListeners=[validate, event("TASK_AFTER_COMPLETE", "Dispatch")]),
            dict(title="等待部门预算", signalWait=dict(name=signal)),
            task("财务汇审", True, dict(type="fixedUsers", users=["${reviewer.uid}"])),
            task("集团确认", True),
        ],
    )
    for key, ref, label, cols in [
        ("ledger", "process", "集团汇总台账", ["PLAN_NO", "BUD_YEAR", "SCOPES", "FINISHED_N", "AMOUNT"]),
        (
            "childLedger",
            "child",
            "部门台账",
            ["PLAN_NO", "BUD_YEAR", "PARENT_ID", "SCOPE_KEY", "DEPT_NAME", "AMOUNT"],
        ),
    ]:
        models[key] = dict(
            type="DW",
            content=dict(
                title=title + label,
                processDefId="${" + ref + ".id}",
                columns=cols,
                sumFields=["AMOUNT"],
                normalEndOnly=True,
                finishedOnly=True,
            ),
        )
    scopes = [
        dict(code="RD", name="研发部", owner=A, amount="150000.25"),
        dict(code="MKT", name="市场部", owner=B, amount="80000.15", draft="85000.15"),
        dict(code="OPS", name="运营部", owner=A, amount="49999.60"),
    ]
    return dict(
        appId=app,
        name=title,
        actors={A: A, B: B},
        budget=True,
        models=models,
        acceptance=dict(
            process="process",
            form="form",
            view="ledger",
            number="BP-" + name + "-001",
            year="2027",
            scopes=scopes,
        ),
    )


def manifest(case):
    rows = case["scopes"]
    require(
        1 <= len(rows) <= 8
        and re.fullmatch("[A-Z0-9-]{1,48}", case["number"])
        and re.fullmatch("20[0-9]{2}", case["year"]),
        "BAD_PLAN",
    )
    parts = []
    seen = set()
    for r in rows:
        code = r["code"]
        require(
            re.fullmatch("[A-Z][A-Z0-9_]{0,9}", code)
            and code not in seen
            and re.fullmatch(r"[\u4e00-\u9fffA-Za-z0-9_-]{1,16}", r["name"])
            and r["owner"] in (A, B),
            "BAD_SCOPE",
        )
        for k in ("amount", "draft"):
            if k in r:
                require(
                    isinstance(r[k], str)
                    and re.fullmatch(r"[0-9]{1,12}\.\d\d", r[k])
                    and Decimal(r[k]) > (0 if "lines" in r else 1),
                    "BAD_AMOUNT",
                )
        require(r.get("draft") != r["amount"], "DRAFT_MUST_CHANGE")
        seen.add(code)
        parts.append(code + ":" + r["name"] + ":" + ("A" if r["owner"] == A else "B"))
    value = ",".join(parts)
    require(len(value) <= 120, "SCOPE_LIST_TOO_LONG")
    return value


def line_values(row, key):
    if "lines" not in row:
        return {"项目支出": Decimal(row[key]) - 1, "管理费用": Decimal(1)}
    values = {
        x["item"]: Decimal(x.get("draft", x["value"]) if key == "draft" else x["value"])
        for x in row["lines"]
    }
    require(
        len(values) == len(row["lines"]) and sum(values.values()) == Decimal(row[key]), "PLAN_LINES_CHANGED"
    )
    return values


def expected_progress(scopes):
    total = Decimal(0)
    result = [[0, "0.00", False]]
    for index, row in enumerate(scopes, 1):
        if "draft" in row:
            result.append([index - 1, format(total, ".2f"), False])
        total += Decimal(row["amount"])
        result.append([index, format(total, ".2f"), index == len(scopes)])
    return result


def check_comments(status, records):
    actual = status["comments"]
    require(
        not status["commentsTruncated"]
        and status["commentCount"] == len(actual) == len(records)
        and {
            (x["taskInstanceId"], x["createUser"], x["activityName"], x["actionName"], x["message"])
            for x in actual
        }
        == set(records),
        "BUDGET_COMMENTS",
    )


def check_ledger(data, expected):
    require(data["total"] == len(data["items"]) == len(expected), "BUDGET_LEDGER_COUNT")
    if expected:
        total = sum(expected)
        require(
            sorted(Decimal(str(x["AMOUNT"])) for x in data["items"]) == sorted(expected)
            and all(Decimal(str(data["totals"]["AMOUNT"][k])) == total for k in ("sum", "total")),
            "BUDGET_LEDGER_TOTAL",
        )


async def run(p, write, graph, child_graph, sub, rev, diagnostic):
    case = p.spec["acceptance"]
    scopes = case["scopes"]
    mapping = manifest(case)
    if "planTitles" in p.spec:
        from plan_7 import scope

        for row in scopes:
            require(
                scope({k: v for k, v in row.items() if k not in ("amount", "draft")}) == row,
                "PLAN_LINES_CHANGED",
            )
    models = p.state["models"]
    if p.spec.get("budgetDurable"):
        require("reconcile" in models, "RECONCILE_MODEL_MISSING")
    users = p.users()
    roster = p.spec.get("roster", False)
    if roster:
        import roster_7

        expected_rows = roster_7.records(scopes, users)

    def same_manifest(value):
        return roster_7.matches(value or "", expected_rows) if roster else value == mapping

    channels = {A: sub, B: rev}
    number = case["number"]
    year = case["year"]
    pid = models["process"]["id"]
    cid = models["child"]["id"]
    signal = p.java_bindings()["budget.signal"]
    require(p.state.get("childGrant") == [cid, p.state["grant"][1]], "CHILD_GRANT_MISMATCH")
    for alias in {r["owner"] for r in scopes}:
        identity = await channels[alias]("process.start.check", processDefId=cid)
        require(
            identity["uid"] == users[alias]
            and (not write or (identity["canStart"] and identity["versionMatched"])),
            "CHILD_START_DENIED",
        )
    nodes = {
        x["title"]: x["id"] for g in (graph, child_graph) for x in g["nodes"] if x["type"] == "userTask"
    }
    custom = "planTitles" in p.spec
    titles = p.spec.get("planTitles", ["计划下发", "财务汇审", "集团确认", "部门编制", "部门复核"])
    require(len(nodes) == 5 and set(nodes) == set(titles), "BUDGET_NODES")
    issue, review, confirm, edit, approve = titles
    subject = p.spec["name"] if custom else "年度预算"
    issue_message = "按责任清单下发" + subject
    steps = p.state.setdefault("steps", {})
    progress = p.state.setdefault("progress", [])

    async def ledger(key):
        return await sub("dw.query", dwViewId=models[key]["id"])

    if not write:
        require(p.state.get("waitId") and progress == expected_progress(scopes), "MISSING_SIGNAL_EVIDENCE")
    if not p.state.get("iid"):
        require(write, "NO_RECORDED_TEST")
        check_ledger(await ledger("ledger"), [])
        check_ledger(await ledger("childLedger"), [])
        p.begin("budget.start")
        r = await sub(
            "instance.start",
            processDefId=pid,
            businessKey=number,
            title=year + (subject if custom else "集团预算") + "-" + number,
        )
        require(r["starter"] == users[A] and r["versionMatched"], "START_UNCONFIRMED")
        p.finish(iid=r["processInstanceId"])
    parent = p.state["iid"]
    variables = ["BP_MANIFEST", "BP_DONE", "BP_TOTAL"] + ["BP_CHILD_" + x["code"] for x in scopes]

    async def status(iid, owner):
        main = iid == parent
        st = await channels[owner](
            "process.status.get",
            processInstanceId=iid,
            includeComments=True,
            variableNames=variables if main else ["BP_PARENT", "BP_SCOPE"],
        )
        require(
            st["processDefinitionId"] == (pid if main else cid) and not st["exception"] and st["started"],
            "BUDGET_INSTANCE",
        )
        if main:
            require(st["businessKey"] == number, "BUDGET_KEY")
        return st

    async def inbox(alias, iid):
        return (await channels[alias]("task.list.mine", processInstanceId=iid))["items"]

    async def active(iid, owner, alias, title, readonly):
        require(write, "BUDGET_IN_PROGRESS")
        st = await status(iid, owner)
        items = await inbox(alias, iid)
        require(
            len(items) == len(st["tasks"]) == 1 and not await inbox(B if alias == A else A, iid),
            "BUDGET_INBOX",
        )
        t = items[0]
        tid = t["taskInstanceId"]
        live = st["tasks"][0]
        require(
            t["activityDefinitionId"] == nodes[title]
            and live["taskInstanceId"] == tid
            and live["target"] == users[alias],
            "BUDGET_TASK",
        )
        f = await channels[alias]("form.runtime.get", taskInstanceId=tid)
        require(
            f["formDefId"] == models["form" if iid == parent else "childForm"]["id"]
            and f["readonly"] == readonly
            and (not readonly or not any(f["editable"].values())),
            "BUDGET_FORM",
        )
        return tid, f

    async def save(alias, tid, form, data):
        p.begin("budget.save")
        out = await channels[alias](
            "form.runtime.save", taskInstanceId=tid, revision=form["revision"], values=data
        )
        require(out["saved"], "BUDGET_SAVE")
        f = await channels[alias]("form.runtime.get", taskInstanceId=tid)
        require(
            not f["isCreate"]
            and all(
                f["values"].get(k) == v
                if isinstance(v, str)
                else Decimal(str(f["values"][k])) == Decimal(str(v))
                for k, v in data.items()
            ),
            "BUDGET_READBACK",
        )
        p.finish()

    async def submit(key, iid, alias, tid, action, message):
        p.begin("budget.complete:" + key)
        r = await channels[alias]("task.complete", taskInstanceId=tid, outcome=action, comment=message)
        require(
            r["processInstanceId"] == iid and r["taskInstanceId"] == tid and r["outcome"] == action,
            "BUDGET_COMPLETE",
        )
        steps[key] = tid
        p.finish()

    if "issue" not in steps:
        tid, form = await active(parent, A, A, issue, False)
        require(form["isCreate"], "PLAN_ALREADY_EDITED")
        data = dict(PLAN_NO=number, BUD_YEAR=year, FINISHED_N=0, AMOUNT=0)
        if not roster:
            data["SCOPES"] = mapping
        await save(A, tid, form, data)
        if roster:
            await roster_7.grid(p, sub, tid, expected_rows, True)
        await submit("issue", parent, A, tid, "提交", issue_message)

    async def snapshot(count, total):
        ready = count == len(scopes)
        for _ in range(12):
            st = await status(parent, A)
            v = st["variables"]
            if v.get("BP_DONE") == str(count) and bool(st["tasks"]) == ready:
                break
            await asyncio.sleep(0.4)
        require(
            same_manifest(v.get("BP_MANIFEST"))
            and v.get("BP_DONE") == str(count)
            and Decimal(str(v["BP_TOTAL"])) == total
            and not st["ended"]
            and len(st["tasks"]) == int(ready),
            "BUDGET_PROGRESS",
        )
        diag = await diagnostic("diagnostic.process.snapshot", processInstanceId=parent)
        items = diag["activeTasks"]
        require(len(items) == 1 and diag["humanTaskCount"] == int(ready), "BUDGET_ACTIVITY")
        if not ready:
            require(
                items[0]["signal"] == signal
                and items[0]["instanceScoped"]
                and p.state.setdefault("waitId", items[0]["id"]) == items[0]["id"]
                and not await inbox(A, parent)
                and not await inbox(B, parent),
                "WAIT_SUBSCRIPTION",
            )
        else:
            require(
                st["tasks"][0]["activityDefinitionId"] == nodes[review] and not items[0].get("signal"),
                "SIGNAL_NOT_CONSUMED",
            )
        check_ledger(await ledger("ledger"), [])
        progress.append([count, format(total, ".2f"), ready])
        p.finish()
        return v

    if not p.state.get("children"):
        require(write, "MISSING_CHILD_BINDINGS")
        v = await snapshot(0, Decimal(0))
        children = {s["code"]: v["BP_CHILD_" + s["code"]] for s in scopes}
        require(all(children.values()) and len(set(children.values())) == len(scopes), "DUPLICATE_CHILD")
        p.finish(children=children)
    children = p.state["children"]
    require(
        set(children) == {r["code"] for r in scopes} and len(set(children.values())) == len(scopes),
        "CHILD_SCOPE_CHANGED",
    )
    total = Decimal(0)
    comments = 3
    for index, row in enumerate(scopes):
        code = row["code"]
        owner = row["owner"]
        other = B if owner == A else A
        child = children[code]
        name = row["name"]
        records = []

        async def child_state():
            st = await status(child, owner)
            require(
                st["businessKey"] == "PLAN7:" + parent + ":" + code
                and st["variables"] == dict(BP_PARENT=parent, BP_SCOPE=code),
                "CHILD_LINK",
            )
            return st

        await child_state()
        for iteration, key in enumerate((["draft"] if "draft" in row else []) + ["amount"]):
            amount = Decimal(row[key])
            prefix = code + "-" + key
            draft = key == "draft"
            expected = line_values(row, key)

            async def grid(alias, tid):
                return await channels[alias](
                    "form.grid.list", taskInstanceId=tid, boName=models["line"]["name"]
                )

            async def check_lines(alias, tid, ro):
                g = await grid(alias, tid)
                require(
                    g["total"] == len(g["items"]) == len(expected)
                    and g["canAdd"] == g["canRemove"] == (not ro)
                    and {x["values"]["ITEM_NAME"]: Decimal(str(x["values"]["COST"])) for x in g["items"]}
                    == expected,
                    "BUDGET_LINES",
                )

            message = name + ("重编提交" if iteration else ("明细提交" if custom else "预算提交")) + str(amount)
            if prefix not in steps:
                tid, f = await active(child, owner, owner, edit, False)
                require(f["isCreate"] == (iteration == 0), "UNEXPECTED_CHILD_DATA")
                await save(
                    owner,
                    tid,
                    f,
                    dict(
                        PLAN_NO=number,
                        BUD_YEAR=year,
                        PARENT_ID=parent,
                        SCOPE_KEY=code,
                        DEPT_NAME=name,
                        AMOUNT=float(amount),
                    ),
                )
                g = await grid(owner, tid)
                require(g["total"] == len(g["items"]) == len(expected) * iteration, "UNEXPECTED_GRID")
                p.begin("budget.lines:" + prefix)
                for label, value in expected.items():
                    args = {}
                    if iteration:
                        old = next(x for x in g["items"] if x["values"]["ITEM_NAME"] == label)
                        previous = line_values(row, "draft")[label]
                        require(Decimal(str(old["values"]["COST"])) == previous, "DRAFT_CHANGED")
                        if previous == value:
                            continue
                        args = dict(rowId=old["rowId"], revision=old["revision"])
                    out = await channels[owner](
                        "form.grid.save",
                        taskInstanceId=tid,
                        boName=models["line"]["name"],
                        values=dict(ITEM_NAME=label, COST=float(value)),
                        **args,
                    )
                    require(out["saved"] and out["created"] == (iteration == 0), "LINE_NOT_SAVED")
                await check_lines(owner, tid, False)
                p.finish()
                await submit(prefix, child, owner, tid, "提交", message)
            records.append((steps[prefix], users[owner], edit, "提交", message))
            action = "退回重编" if draft else "提交"
            comment = ("请调整明细" if custom else "请调整项目支出") if draft else name + "复核同意" + str(amount)
            approval = prefix + "-review"
            if approval not in steps:
                tid, f = await active(child, owner, other, approve, True)
                require(
                    f["values"]["PARENT_ID"] == parent
                    and f["values"]["SCOPE_KEY"] == code
                    and Decimal(str(f["values"]["AMOUNT"])) == amount,
                    "CHILD_VALUES",
                )
                await check_lines(other, tid, True)
                await submit(approval, child, other, tid, action, comment)
            # A confirmed completion may have been followed by an interrupted callback.
            # Resume only the next observable checkpoint, never repeat the submission.
            if (
                write
                and len(progress) == 1 + sum(1 + int("draft" in x) for x in scopes[:index]) + iteration
            ):
                await snapshot(index if draft else index + 1, total if draft else total + amount)
                check_ledger(
                    await ledger("childLedger"),
                    [Decimal(x["amount"]) for x in scopes[: index + int(not draft)]],
                )
            records.append((steps[approval], users[other], approve, action, comment))
        st = await child_state()
        require(
            st["ended"] and st["controlState"] == "end" and not st["tasks"] and not st["activeTaskCount"],
            "CHILD_NOT_ENDED",
        )
        check_comments(st, records)
        comments += len(records)
        total += amount
    records = [(steps["issue"], users[A], issue, "提交", issue_message)]
    for key, title, alias, comment in [
        ("finance", review, B, "汇总复核同意" if custom else "汇总预算复核同意"),
        ("confirm", confirm, A, "确认" + subject),
    ]:
        if key not in steps:
            tid, f = await active(parent, A, alias, title, True)
            require(
                Decimal(str(f["values"]["AMOUNT"])) == total
                and Decimal(str(f["values"]["FINISHED_N"])) == len(scopes),
                "PARENT_VALUES",
            )
            if roster:
                await roster_7.grid(p, channels[alias], tid, expected_rows, False)
            await submit(key, parent, alias, tid, "提交", comment)
        records.append((steps[key], users[alias], title, "提交", comment))
    final = await status(parent, A)
    v = final["variables"]
    check_comments(final, records)
    require(
        final["ended"]
        and final["controlState"] == "end"
        and not final["tasks"]
        and not final["activeTaskCount"]
        and same_manifest(v["BP_MANIFEST"])
        and v["BP_DONE"] == str(len(scopes))
        and Decimal(v["BP_TOTAL"]) == total
        and all(v["BP_CHILD_" + k] == i for k, i in children.items()),
        "BUDGET_FINAL",
    )
    require(progress == expected_progress(scopes), "MISSING_SIGNAL_EVIDENCE")
    parents = await ledger("ledger")
    check_ledger(parents, [total])
    row = parents["items"][0]
    require(
        row["PLAN_NO"] == number
        and (roster or row["SCOPES"] == mapping)
        and str(row["BUD_YEAR"]) == year
        and Decimal(str(row["FINISHED_N"])) == len(scopes),
        "WRONG_PLAN",
    )
    data = await ledger("childLedger")
    check_ledger(data, [Decimal(x["amount"]) for x in scopes])
    require(
        all(x["PLAN_NO"] == number and str(x["BUD_YEAR"]) == year for x in data["items"]),
        "WRONG_CHILD_PLAN",
    )
    require(
        {(r["SCOPE_KEY"], r["PARENT_ID"], Decimal(str(r["AMOUNT"]))) for r in data["items"]}
        == {(r["code"], parent, Decimal(r["amount"])) for r in scopes},
        "DEPT_LEDGER_LINK",
    )
    status_fields = {}
    if p.spec.get("budgetDurable"):
        import budget_status_7 as monitor

        result = await monitor.query(p.folder, monitor.filters(parentId=parent), (p.instance, p.app))
        require(not result["truncated"] and result["returned"] == 1, "RECONCILE_ROW_MISSING")
        item = result["items"][0]
        require(
            item["assessment"] == "ROLLUP_DONE" and item["ended"] and item["completed"] == len(scopes),
            "RECONCILE_NOT_DONE",
        )
        status_fields = dict(rollup=item["state"], stateWrites=item["stateWrites"])
    return dict(
        **status_fields,
        status="VERIFIED",
        children=len(scopes),
        amount=str(total),
        comments=comments,
        pending=0,
        progress=progress,
    )
