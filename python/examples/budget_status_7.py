"""Read-only MCP for one local annual-budget-durable project, or a one-shot CLI query."""
import argparse
import asyncio
from datetime import datetime
import hashlib
import json
import logging
from pathlib import Path
import re
from typing import Literal
from zipfile import ZipFile

from mcp.server.fastmcp import FastMCP
from mcp.types import ToolAnnotations
import delivery_7 as delivery
import first_install_7 as f

State = Literal["RUNNING", "DONE", "FAILED"]
ID = re.compile(r"[A-Za-z0-9_-]{1,64}")
STATES = {"RUNNING", "DONE", "FAILED"}


def require(ok, code):
    if not ok:
        raise ValueError(code)


def filters(parentId=None, idempotencyKey=None, state=None, limit=20):
    require(type(limit) is int and 1 <= limit <= 50, "INVALID_LIMIT")
    if idempotencyKey is not None:
        require(
            isinstance(idempotencyKey, str)
            and idempotencyKey.startswith("ROLLUP:")
            and ID.fullmatch(idempotencyKey[7:]),
            "INVALID_KEY",
        )
        require(parentId is None or parentId == idempotencyKey[7:], "FILTER_CONFLICT")
    if parentId is not None:
        require(isinstance(parentId, str) and ID.fullmatch(parentId), "INVALID_PARENT")
    if state is not None:
        require(state in STATES, "INVALID_STATE")
    require(parentId or idempotencyKey or state, "FILTER_REQUIRED")
    return {
        k: v
        for k, v in dict(parentId=parentId, idempotencyKey=idempotencyKey, state=state, limit=limit).items()
        if v is not None
    }


def assess(item):
    if item["state"] == "FAILED":
        return "CHECK_FAILURE"
    if not item["linksValid"] or item["finishedChildren"] != item["completed"]:
        return "CHECK_CHILDREN"
    if (
        item["exception"]
        or item["errorType"]
        or not 0 <= item["completed"] <= item["expected"] <= 8
        or not item["expected"]
    ):
        return "CHECK_PARENT"
    complete = item["completed"] == item["expected"]
    if item["state"] == "DONE":
        return "ROLLUP_DONE" if complete and not item["waiting"] else "CHECK_PARENT"
    if not item["ended"] and item["waiting"] and not complete:
        return "WAITING_FOR_CHILDREN"
    return "CHECK_PARENT"


def checked(data, app, args):
    require(
        data.get("appId") == app
        and type(data.get("truncated")) is bool
        and isinstance(data.get("items"), list)
        and len(data["items"]) <= args["limit"],
        "INVALID_RESPONSE",
    )
    result = []
    seen = set()
    for raw in data["items"]:
        parent = raw["parentId"]
        key = raw["idempotencyKey"]
        state = raw["state"]
        require(
            ID.fullmatch(parent)
            and key == "ROLLUP:" + parent
            and state in STATES
            and parent not in seen
            and all(args.get(k, raw[k]) == raw[k] for k in ("parentId", "idempotencyKey", "state")),
            "RECORD_MISMATCH",
        )
        seen.add(parent)
        require(
            all(type(raw[k]) is bool for k in ("waiting", "ended", "exception", "linksValid"))
            and all(
                type(raw[k]) is int for k in ("expected", "completed", "stateWrites", "finishedChildren")
            )
            and raw["stateWrites"] > 0,
            "INVALID_STATUS",
        )
        require(
            re.fullmatch(r"(?:REDACTED|[A-Za-z][A-Za-z0-9]{0,48}(?:Exception|Error))?", raw["errorType"])
            and datetime.fromisoformat(raw["updatedAt"]).tzinfo is not None,
            "INVALID_METADATA",
        )
        item = {
            k: raw[k]
            for k in (
                "parentId",
                "idempotencyKey",
                "state",
                "stateWrites",
                "updatedAt",
                "errorType",
                "ended",
                "exception",
                "waiting",
                "expected",
                "completed",
                "linksValid",
                "finishedChildren",
            )
        }
        item["assessment"] = assess(item)
        result.append(item)
    return dict(appId=app, items=result, returned=len(result), truncated=data["truncated"])


def binding(folder):
    instance = f.target()
    f.select_build(instance[0])
    f.verify_files(instance[0], f.package())
    project = delivery.Project(folder.resolve(), instance)
    require(
        project.spec.get("budgetDurable") is True
        and project.state.get("models", {}).get("reconcile", {}).get("type") == "BO",
        "DURABLE_PROJECT_REQUIRED",
    )
    jar = project.install / "lib" / (project.app + ".jar")
    require(
        jar.resolve() == jar
        and jar.is_file()
        and hashlib.sha256(jar.read_bytes()).hexdigest() == project.state.get("deployed"),
        "DEPLOYMENT_MISMATCH",
    )
    with ZipFile(jar) as z:
        require(
            project.app.replace(".", "/") + "/controller/BudgetStatus.class" in z.namelist(),
            "UPGRADE_BUDGET_APP",
        )
    return project


async def query(folder, args, expected=None):
    project = binding(folder)
    require(expected is None or expected == (project.instance, project.app), "PROJECT_CHANGED")
    async with delivery.connection(project.instance, "admin") as (_, client):
        data = await client._request_cmd(project.app + "_budget_status", args)
    return checked(data, project.app, args)


def server(folder):
    project = binding(folder)
    expected = (project.instance, project.app)
    mcp = FastMCP("budget-status-7")

    @mcp.tool(
        annotations=ToolAnnotations(
            readOnlyHint=True, destructiveHint=False, idempotentHint=True, openWorldHint=False
        )
    )
    async def budget_rollup_status(
        parentId: str | None = None,
        idempotencyKey: str | None = None,
        state: State | None = None,
        limit: int = 20,
    ) -> dict:
        """只读查询本应用的预算归集记录。至少给父实例 ID、ROLLUP:父实例ID 或状态之一。多个条件取交集，最近更新优先，最多 50 条。stateWrites 是状态写入次数。不会触发补偿。"""
        try:
            args = filters(parentId, idempotencyKey, state, limit)
        except ValueError as exc:
            raise ValueError(str(exc)) from None
        try:
            return await query(folder, args, expected)
        except Exception:
            raise ValueError("BUDGET_QUERY_FAILED") from None

    return mcp


def main():
    logging.disable(logging.CRITICAL)
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--project", type=Path, required=True)
    parser.add_argument("--stdio", action="store_true")
    parser.add_argument("--parent-id")
    parser.add_argument("--idempotency-key")
    parser.add_argument("--state", choices=sorted(STATES))
    parser.add_argument("--limit", type=int, default=20)
    args = parser.parse_args()
    try:
        if args.stdio:
            server(args.project).run(transport="stdio")
            return
        values = filters(args.parent_id, args.idempotency_key, args.state, args.limit)
        print(json.dumps(asyncio.run(query(args.project, values)), ensure_ascii=False))
    except Exception as exc:
        code = str(exc) if isinstance(exc, ValueError) else getattr(exc, "error_code", None)
        raise SystemExit(
            code if code and re.fullmatch("[A-Z_]{1,60}", code) else "BUDGET_QUERY_FAILED"
        ) from None


if __name__ == "__main__":
    main()
