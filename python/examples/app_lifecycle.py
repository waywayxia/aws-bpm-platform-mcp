"""Call the published application lifecycle tools; prepare binary packages locally."""
from __future__ import annotations

import argparse
import asyncio
import base64
import getpass
import hashlib
import json
import math
import os
from pathlib import Path
import re
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))
from aws_dynamic_mcp.aws_gateway import AwsGatewayClient, AwsGatewayError, GatewaySettings

from aws_dynamic_mcp.profiles import remote_admin, local_app_admin

MAX_UPLOAD_BYTES = 700 * 1024
APP_ID = re.compile(r"com\.awspaas\.user\.apps\.[a-z][a-z0-9]*(?:\.[a-z][a-z0-9]*)*\Z")


def prepare_upload(app_id: str, path: Path, mode: str) -> dict:
    if not APP_ID.fullmatch(app_id):
        raise ValueError("appId 须为小写 com.awspaas.user.apps.* 标识")
    if mode not in {"INSTALL", "UPGRADE"}:
        raise ValueError("mode 须为 INSTALL 或 UPGRADE")
    if path.name != app_id + ".app":
        raise ValueError("包名须与目标应用相符：appId.app")
    with path.open("rb") as stream:
        content = stream.read(MAX_UPLOAD_BYTES + 1)
    if not content or len(content) > MAX_UPLOAD_BYTES:
        raise ValueError("MCP 上传要求非空且不超过 700KiB；大包使用平台控制台上传")
    return {
        "appId": app_id,
        "mode": mode,
        "sha256": hashlib.sha256(content).hexdigest(),
        "contentBase64": base64.b64encode(content).decode("ascii"),
    }


def timeout_seconds(value: str) -> float:
    number = float(value)
    if not math.isfinite(number) or not 1 <= number <= 600:
        raise argparse.ArgumentTypeError("timeout-seconds 须在1至600秒之间")
    return number


def parser() -> argparse.ArgumentParser:
    p = argparse.ArgumentParser(description=__doc__)
    target = p.add_mutually_exclusive_group()
    target.add_argument('--remote', metavar='NAME', help='Dedicated AWS 7 remote administrator target')
    target.add_argument("--base-url", default="http://127.0.0.1:8088/portal")
    p.add_argument("--app-admin", action="store_true", help="Use a dedicated AWS 7 administrator environment")
    p.add_argument("--timeout-seconds", type=timeout_seconds, default=320, help="请求等待预算；7生命周期工具最多300秒，超时不自动重试")
    sub = p.add_subparsers(dest="operation", required=True)
    for op in ["get", "create", "restart", "distribute", "upload", "install", "upgrade", "listener-get", "listener-set"]:
        cmd = sub.add_parser(op)
        cmd.add_argument("app_id")
        if op == "listener-set":
            cmd.add_argument("--expected", required=True, help="Exact current value, including an empty string")
            cmd.add_argument("--mode", required=True, choices=["register", "clear"])
            cmd.add_argument("--confirm", required=True, choices=["UPDATE_APP_PLUGIN_LISTENER"])
        if op == "create":
            cmd.add_argument("--name", required=True)
            cmd.add_argument("--version", default="1.0.1")
            cmd.add_argument("--description", default="")
        if op == "upload":
            cmd.add_argument("package", type=Path)
            cmd.add_argument("--mode", choices=["INSTALL", "UPGRADE"], default="INSTALL")
        if op in {"install", "upgrade"}:
            cmd.add_argument("--sha256", required=True)
            cmd.add_argument("--no-start", action="store_true")
    return p


async def run(args: argparse.Namespace) -> None:
    payload = {"appId": args.app_id}
    action = "app." + args.operation
    if args.operation in {"listener-get", "listener-set"}:
        action = "app.plugin_listener." + args.operation.split("-")[1]
        if args.operation == "listener-set":
            payload.update(expectedPluginListener=args.expected, confirm=args.confirm,
                           pluginListener=args.app_id + ".Plugins" if args.mode == "register" else "")
    elif args.operation == "create":
        payload.update(name=args.name, version=args.version, description=args.description)
    elif args.operation == "upload":
        action = "app.package.upload"
        payload = prepare_upload(args.app_id, args.package, args.mode)
    elif args.operation in {"install", "upgrade"}:
        payload.update(sha256=args.sha256, startAfter=not args.no_start)
    if args.remote is not None:
        if not args.app_admin:
            raise ValueError('--remote requires --app-admin')
        gateway = remote_admin(args.remote, profile='app-admin', timeout=args.timeout_seconds)
    elif args.app_admin:
        gateway = local_app_admin(args.base_url, timeout=args.timeout_seconds)
    else:
        sid = os.environ.get("AWS_MCP_SID", "").strip() or getpass.getpass("管理员 SID（不回显）: ").strip()
        gateway = AwsGatewayClient(GatewaySettings(args.base_url, sid=sid, timeout_seconds=args.timeout_seconds))
    try:
        result = await gateway.execute(action_code=action, version="1", arguments=payload)
        print(json.dumps(result, ensure_ascii=False, indent=2))
    finally:
        await gateway.close()


if __name__ == "__main__":
    try:
        asyncio.run(run(parser().parse_args()))
    except (ValueError, OSError, AwsGatewayError) as exc:
        print(str(exc), file=sys.stderr)
        raise SystemExit(1)
