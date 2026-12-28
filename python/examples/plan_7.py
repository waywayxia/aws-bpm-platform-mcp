"""Compile an additive plan into the durable single-node workflow contract."""
from decimal import Decimal
import re
from budget_7 import A, B, require, manifest


def label(value):
    require(isinstance(value, str) and re.fullmatch(r"[一-鿿a-zA-Z0-9_-]{1,16}", value), "INVALID_PLAN_LABEL")
    return value


def value(text):
    require(
        isinstance(text, str) and re.fullmatch(r"[0-9]{1,12}[.][0-9]{2}", text) and Decimal(text) > 0,
        "BAD_AMOUNT",
    )
    return Decimal(text)


def scope(row):
    require(
        isinstance(row, dict)
        and set(row) == {"code", "name", "owner", "lines"}
        and isinstance(row["code"], str)
        and isinstance(row["name"], str),
        "BAD_SCOPE",
    )
    lines = row["lines"]
    require(isinstance(lines, list) and 1 <= len(lines) <= 10, "BAD_PLAN_LINES")
    final = {}
    draft = {}
    for line in lines:
        require(
            isinstance(line, dict) and set(line) in ({"item", "value"}, {"item", "value", "draft"}),
            "BAD_PLAN_LINE",
        )
        item = label(line["item"])
        require(item not in final, "DUPLICATE_PLAN_ITEM")
        final[item] = value(line["value"])
        draft[item] = value(line.get("draft", line["value"]))
    result = dict(row, amount=str(sum(final.values())))
    if draft != final:
        result["draft"] = str(sum(draft.values()))
    return result


def configure(spec, config):
    optional = dict(
        scopeTitle="责任范围",
        itemTitle="明细项目",
        metric="数值",
        reviewTitle="汇总复核",
        confirmTitle="最终确认",
        actors={A: A, B: B},
    )
    required = {"number", "year", "scopes"}
    require(
        isinstance(config, dict) and required <= config.keys() <= required | optional.keys(),
        "BAD_PLAN_CONFIG",
    )
    options = {**optional, **config}
    actors = options["actors"]
    require(
        isinstance(actors, dict)
        and set(actors) == {A, B}
        and all(
            isinstance(x, str)
            and re.fullmatch("[A-Za-z0-9_-]{1,40}", x)
            and x.lower() not in ("admin", "model")
            for x in actors.values()
        )
        and len(set(x.lower() for x in actors.values())) == 2,
        "WRONG_ACTORS",
    )
    spec["actors"] = actors
    require(
        isinstance(config["number"], str)
        and len(config["number"]) <= 36
        and isinstance(config["year"], str)
        and isinstance(config["scopes"], list)
        and 1 <= len(config["scopes"]) <= 8,
        "BAD_PLAN",
    )
    case = spec["acceptance"]
    case.update(number=config["number"], year=config["year"], scopes=[scope(x) for x in config["scopes"]])
    manifest(case)
    unit, item, metric, review, confirm = [
        label(options[k]) for k in ("scopeTitle", "itemTitle", "metric", "reviewTitle", "confirmTitle")
    ]
    titles = ["计划下发", review, confirm, "子单编制", "子单复核"]
    require(len(set(titles + ["等待子单"])) == 6, "DUPLICATE_PLAN_NODE")
    spec["planTitles"] = titles
    models = spec["models"]
    names = dict(
        bo="总计划",
        dept="子计划",
        line="项目明细",
        form="总计划单",
        childForm="子计划单",
        process="总计划审批",
        child="子计划审批",
        ledger="汇总台账",
        childLedger="子计划台账",
    )
    for key, name in names.items():
        content = models[key]["content"]
        content["title"] = spec["name"] + name
        labels = dict(
            BUD_YEAR="计划年度",
            DEPT_NAME=unit,
            ITEM_NAME=item,
            COST=metric,
            AMOUNT=("总计" if key in ("bo", "form") else "小计") + metric,
        )
        for field in content.get("fields", []):
            field["title"] = labels.get(field["name"], field["title"])
    grid = models["childForm"]["content"]["grids"][0]
    grid.update(title="项目明细", fields=models["line"]["content"]["fields"])
    for key, labels in [("process", [titles[0], "等待子单", review, confirm]), ("child", titles[3:])]:
        for task, title in zip(models[key]["content"]["tasks"], labels, strict=True):
            task["title"] = title
