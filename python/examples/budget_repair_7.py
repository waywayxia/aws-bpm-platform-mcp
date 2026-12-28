"""Explicit, project-bound single-parent budget repair. Never replay a write on timeout."""
import argparse
import asyncio
import json
import logging
from pathlib import Path
import re
from typing import Literal
from zipfile import ZipFile
from mcp.server.fastmcp import FastMCP
from mcp.types import ToolAnnotations
import budget_status_7 as status
import delivery_7 as d


def request(parent, preview=None, wait=None, confirm=None):
    status.require(status.ID.fullmatch(parent), "INVALID_PARENT")
    if preview is None and wait is None and confirm is None:
        return dict(parentId=parent, action="preview")
    status.require(
        preview
        and re.fullmatch("[a-f0-9-]{36}", preview)
        and wait
        and status.ID.fullmatch(wait)
        and confirm == "REPAIR_ONE",
        "REQUIRE_PREVIEW_AND_CONFIRM",
    )
    return dict(parentId=parent, action="apply", previewId=preview, waitId=wait, confirm=confirm)


def bind(folder):
    p = status.binding(folder)
    with ZipFile(p.install / "lib" / (p.app + ".jar")) as jar:
        status.require(
            p.app.replace(".", "/") + "/controller/RepairController.class" in jar.namelist(),
            "UPGRADE_BUDGET_APP",
        )
    return p


async def invoke(folder, args, expected=None):
    p = bind(folder)
    status.require(
        expected is None or (p.app, p.instance, p.state["deployed"]) == expected, "PROJECT_CHANGED"
    )
    write = args["action"] == "apply"
    async with d.connection(p.instance, "model") as (read, _):
        await p.audit(read)
    async with d.connection(p.instance, "admin") as (_, client):
        try:
            result = await client._request_cmd(p.app + "_budget_repair", args)
            status.require(
                result["parentId"] == args["parentId"]
                and result["status"] in (["APPLIED"] if write else ["PREVIEW", "NO_CHANGE"]),
                "UNCONFIRMED",
            )
            if write:
                status.require(result["waitId"] == args["waitId"], "UNCONFIRMED")
                data = await client._request_cmd(p.app + "_budget_status", {"parentId": args["parentId"]})
                data = status.checked(data, p.app, status.filters(parentId=args["parentId"]))
                status.require(data["returned"] == 1 and not data["truncated"], "UNCONFIRMED")
                item = data["items"][0]
                status.require(
                    item["completed"] == result["completed"]
                    and item["linksValid"]
                    and item["waiting"] != result["signal"]
                    and (not result["signal"] or item["assessment"] == "ROLLUP_DONE"),
                    "UNCONFIRMED",
                )
                result["readback"] = item["assessment"]
            return result
        except Exception as exc:
            code = getattr(exc, "error_code", None)
            if code not in {
                "PARENT_INACTIVE",
                "NOT_WAITING",
                "INVALID_PREVIEW",
                "STALE_PREVIEW",
                "JOB_MISMATCH",
                "CHILD_ABNORMAL",
                "CHILD_MISMATCH",
                "MANIFEST_CHANGED",
                "FORBIDDEN",
                "PREVIEW_LIMIT",
                "CHILD_NOT_STARTABLE",
                "CHECK_BINDINGS",
            }:
                code = "OUTCOME_UNKNOWN" if write else "PREVIEW_FAILED"
            raise ValueError(code) from None


def server(folder, enable_apply):
    p = bind(folder)
    expected = (p.app, p.instance, p.state["deployed"])
    mcp = FastMCP("budget-repair-7")

    @mcp.tool(
        annotations=ToolAnnotations(
            readOnlyHint=True, destructiveHint=False, idempotentHint=False, openWorldHint=False
        )
    )
    async def budget_repair_preview(parentId: str) -> dict:
        """预览单个总计划的待启动范围、金额及信号。预览五分钟有效，不改业务数据。"""
        return await invoke(folder, request(parentId), expected)

    if enable_apply:

        @mcp.tool(
            annotations=ToolAnnotations(
                readOnlyHint=False, destructiveHint=True, idempotentHint=False, openWorldHint=False
            )
        )
        async def budget_repair_apply(
            parentId: str, previewId: str, waitId: str, confirm: Literal["REPAIR_ONE"]
        ) -> dict:
            """仅按核对过的单次预览执行。可能启动已有子单、写回预算、恢复父流程。超时先回查，不自动重试。"""
            return await invoke(folder, request(parentId, previewId, waitId, confirm), expected)

    return mcp


def main():
    logging.disable(logging.CRITICAL)
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--project", type=Path, required=True)
    parser.add_argument("--stdio", action="store_true")
    parser.add_argument("--enable-apply", action="store_true")
    for name in ["parent-id", "preview-id", "wait-id", "confirm"]:
        parser.add_argument("--" + name)
    a = parser.parse_args()
    try:
        if a.stdio:
            server(a.project, a.enable_apply).run(transport="stdio")
            return
        args = request(a.parent_id or "", a.preview_id, a.wait_id, a.confirm)
        status.require(a.enable_apply == (args["action"] == "apply"), "CHECK_APPLY_FLAG")
        print(json.dumps(asyncio.run(invoke(a.project, args)), ensure_ascii=False))
    except Exception as e:
        raise SystemExit(
            str(e) if re.fullmatch("[A-Z_]{1,48}", str(e)) else "CHECK_PROJECT_AND_STATE"
        ) from None


if __name__ == "__main__":
    main()
