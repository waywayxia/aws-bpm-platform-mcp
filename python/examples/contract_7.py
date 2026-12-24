"""Two ordinary users, three parallel branches and a single round of explicit voting."""
from decimal import Decimal
from collections import Counter
import re
from first_install_7 import Stop

A, B = "submitter", "reviewer"
VOTE = "合同会签"
ARCHIVE = "任选一人归档"
BRANCHES = [("业务审查", A), ("财务审查", B), ("法务审查", A)]


def require(test, code):
    if not test:
        raise Stop(code)


def steps(revise):
    branches = BRANCHES[::-1] if revise else BRANCHES
    votes = [(VOTE, A), (VOTE, B)]
    result = [([("申报", A)], "提交", "合同送审")]
    for i, (title, _) in enumerate(branches):
        result.append((branches[i:], "提交", title + "完成"))
    result.extend(
        [
            (votes, "不同意" if revise else "同意", "付款条款需调整" if revise else "同意合同文本"),
            (votes[1:], "同意", "同意合同条款"),
            ([("核对票决", B)], "提交", "核对两人签署结果"),
        ]
    )
    result.append(
        ([("修订登记", A)] if revise else [(ARCHIVE, B), (ARCHIVE, A)], "提交", "登记修订要求" if revise else "合同归档")
    )
    return result


def task_map(tasks, expected, nodes, users):
    actual = {(t["activityDefinitionId"], t["target"]): t["taskInstanceId"] for t in tasks}
    keys = {(nodes[name]["id"], users[alias]) for name, alias in expected}
    require(
        set(actual) == keys and len(tasks) == len(keys) == len(set(actual.values())),
        "CONTRACT_TASK_SET_MISMATCH",
    )
    return {(name, alias): actual[nodes[name]["id"], users[alias]] for name, alias in expected}


def ledger_check(report, expected):
    items = report["items"]
    require(
        report["total"] == len(items) == len(expected)
        and {x["DOC_NO"]: (Decimal(str(x["AMOUNT"])), x["VERDICT"]) for x in items} == expected,
        "CONTRACT_LEDGER_MISMATCH",
    )
    if expected:
        require(
            all(
                Decimal(str(report["totals"]["AMOUNT"][k])) == sum(v[0] for v in expected.values())
                for k in ("sum", "total")
            ),
            "CONTRACT_LEDGER_TOTAL",
        )


def check_votes(st, done, changes):
    comments = st["comments"]
    require(
        not st["commentsTruncated"] and st["commentCount"] == len(comments) == len(done) + len(changes),
        "CONTRACT_COMMENT_COUNT",
    )
    actions = [c for c in comments if c["actionName"] in ("增加人员", "删除人员")]
    require(Counter(c["actionName"] for c in actions) == Counter(changes), "CONTRACT_PARTICIPANT_LOG")
    require(
        Counter(
            (c["taskInstanceId"], c["activityName"], c["createUser"], c["actionName"], c["message"])
            for c in comments
            if c not in actions
        )
        == Counter(done),
        "CONTRACT_SIGNATURES",
    )


def check_history(status, done, nodes, uid, skipped):
    history = status["myTaskHistory"]
    require(
        not status["myTaskHistoryTruncated"]
        and len({t["taskInstanceId"] for t in history}) == len(history),
        "CONTRACT_HISTORY_INCOMPLETE",
    )
    expected = {(tid, nodes[name]["id"]) for tid, name, user, _, _ in done if user == uid}
    actual = {
        (t["taskInstanceId"], t["activityDefinitionId"]) for t in history if t["controlState"] == "complete"
    }
    other = [
        (t["activityDefinitionId"], t["controlState"]) for t in history if t["controlState"] != "complete"
    ]
    require(
        expected == actual and other == ([(nodes[ARCHIVE]["id"], "delete")] if skipped else []),
        "CONTRACT_HISTORY_MISMATCH",
    )


async def run(project, write, graph, sub, rev, extra):
    spec = project.spec["acceptance"]
    models = project.state["models"]
    users = project.users()
    channels = {A: sub, B: rev}
    pid = models["process"]["id"]
    fid = models["form"]["id"]
    view = models["ledger"]["id"]
    nodes = {n["title"]: n for n in graph["nodes"] if n["type"] == "userTask"}
    require(
        len(nodes) == 8
        and nodes[VOTE]["route"]["completionCondition"] == 1
        and nodes[ARCHIVE]["route"]["completionCondition"] == 0.5
        and [i["actionName"] for i in nodes[VOTE]["menus"]] == ["同意", "不同意"],
        "CONTRACT_MODEL_MISMATCH",
    )
    if extra:
        require(
            write
            and re.fullmatch(r"[A-Za-z0-9_.-]{1,64}", extra)
            and extra.lower() not in {"admin", *(u.lower() for u in users.values())},
            "INVALID_EXTRA_PARTICIPANT",
        )
    records = project.state.setdefault("contracts", {})
    expected = {}
    logs = 0

    async def ledger():
        ledger_check(await sub("dw.query", dwViewId=view), expected)

    for revise in (False, True):
        number = spec["number"] + ("-R" if revise else "-Y")
        amount = Decimal("8000.01" if revise else "12000.02")
        verdict = "REVISE" if revise else "APPROVED"
        record = records.setdefault(number, {"ids": [], "changes": []})
        require(
            len(record["ids"]) <= len(steps(revise)) and record["changes"] in ([], ["增加人员", "删除人员"]),
            "CONTRACT_RECORD_MISMATCH",
        )
        if not record.get("iid"):
            require(write, "CONTRACT_NOT_STARTED")
            await ledger()
            project.begin("contract.start:" + number)
            result = await sub(
                "instance.start",
                processDefId=pid,
                businessKey=number,
                title=project.spec["name"] + "-" + number,
            )
            require(result["starter"] == users[A] and result["versionMatched"], "START_UNCONFIRMED")
            record["iid"] = result["processInstanceId"]
            project.finish()
        iid = record["iid"]
        done = []
        changes = record["changes"]

        async def state():
            st = await sub(
                "process.status.get",
                processInstanceId=iid,
                includeComments=True,
                variableNames=["DELIVERY_RECEIPT", "CONTRACT_VERDICT"],
            )
            require(
                st["processDefinitionId"] == pid and st["businessKey"] == number and not st["exception"],
                "WRONG_CONTRACT",
            )
            return st

        async def inbox(alias):
            r = await channels[alias]("task.list.mine", processInstanceId=iid)
            require(r["total"] == len(r["items"]), "INCOMPLETE_INBOX")
            return {t["taskInstanceId"] for t in r["items"]}

        for index, (active, choice, message) in enumerate(steps(revise)):
            name, alias = active[0]
            actor = channels[alias]
            if index < len(record["ids"]):
                done.append((record["ids"][index], name, users[alias], choice, message))
                continue
            require(write, "CONTRACT_IN_PROGRESS")
            st = await state()
            check_votes(st, done, changes)
            tasks = task_map(st["tasks"], active, nodes, users)
            tid = tasks[name, alias]
            if index:
                require(st["variables"].get("DELIVERY_RECEIPT") == iid, "CONTRACT_RECEIPT")
            if index == 7:
                require(st["variables"].get("CONTRACT_VERDICT") == verdict, "CONTRACT_DECISION")
            for role in channels:
                require(
                    await inbox(role) == {v for (_, a), v in tasks.items() if a == role},
                    "CONTRACT_INBOX_MISMATCH",
                )
            form = await actor("form.runtime.get", taskInstanceId=tid)
            require(form["formDefId"] == fid and form["readonly"] == bool(index), "CONTRACT_FORM_ACCESS")
            if not index and form["isCreate"]:
                project.begin("contract.save")
                saved = await sub(
                    "form.runtime.save",
                    taskInstanceId=tid,
                    revision=form["revision"],
                    values=dict(DOC_NO=number, AMOUNT=float(amount)),
                )
                require(saved["saved"], "SAVE_UNCONFIRMED")
                form = await sub("form.runtime.get", taskInstanceId=tid)
                project.finish()
            require(
                form["values"].get("DOC_NO") == number and Decimal(str(form["values"]["AMOUNT"])) == amount,
                "CONTRACT_VALUES",
            )
            if index == 4 and extra and not revise and not changes:
                project.begin("contract.participants")
                for op, by, label, count in [
                    ("addParticipant", A, "增加人员", 3),
                    ("removeParticipant", B, "删除人员", 2),
                ]:
                    result = await channels[by](
                        "task.collaborate",
                        operation=op,
                        taskInstanceId=tasks[VOTE, by],
                        target=extra,
                        comment="测试会签成员调整",
                    )
                    require(
                        result["verified"]
                        and result["nodeTaskCount"] == count
                        and result["operation"] == op
                        and result["processInstanceId"] == iid,
                        "CONTRACT_CHANGE_UNCONFIRMED",
                    )
                    changed = await state()
                    after = task_map(
                        changed["tasks"],
                        active + ([(VOTE, "extra")] if count == 3 else []),
                        nodes,
                        dict(users, extra=extra),
                    )
                    require(all(after[k] == v for k, v in tasks.items()), "CONTRACT_TASK_REPLACED")
                    changes.append(label)
                    check_votes(changed, done, changes)
                project.finish()
            await ledger()
            project.begin("contract.complete:" + str(index))
            r = await actor("task.complete", taskInstanceId=tid, outcome=choice, comment=message)
            require(
                r["processInstanceId"] == iid and r["taskInstanceId"] == tid and r["outcome"] == choice,
                "CONTRACT_UNCONFIRMED",
            )
            record["ids"].append(tid)
            project.finish()
            done.append((tid, name, users[alias], choice, message))
        final = await state()
        check_votes(final, done, changes)
        require(
            final["ended"]
            and final["controlState"] == "end"
            and not final["tasks"]
            and not final["activeTaskCount"]
            and not await inbox(A)
            and not await inbox(B),
            "CONTRACT_NOT_ENDED",
        )
        require(
            final["variables"].get("DELIVERY_RECEIPT") == iid
            and final["variables"].get("CONTRACT_VERDICT") == verdict,
            "CONTRACT_VERDICT_MISMATCH",
        )
        for alias in (A, B):
            history = await channels[alias](
                "process.status.get", processInstanceId=iid, includeMyTaskHistory=True
            )
            check_history(history, done, nodes, users[alias], not revise and alias == A)
        expected[number] = (amount, verdict)
        logs += len(changes)
    await ledger()
    return dict(
        status="VERIFIED",
        rows=2,
        approved=1,
        revisionRequired=1,
        taskComments=2 * len(steps(False)),
        votes=4,
        participantActions=logs,
        pending=0,
    )
