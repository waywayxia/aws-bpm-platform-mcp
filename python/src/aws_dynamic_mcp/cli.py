from __future__ import annotations

import argparse
import asyncio
import ipaddress
import logging
import os
import sys

import uvicorn

from .aws_gateway import DEFAULT_SESSION_ERROR_CODES, AwsGatewayClient, GatewaySettings
from .profiles import ADMIN_ENV, ProfileGateway, local_app_admin, remote_admin, local_inspect
from .server import DynamicMcpServer, ServerSettings


def env_bool(name: str, default: bool) -> bool:
    value = os.getenv(name)
    if value is None:
        return default
    return value.strip().lower() not in {"0", "false", "no", "off"}


def _session_error_codes(raw: str | None) -> tuple[str, ...]:
    if not raw:
        return DEFAULT_SESSION_ERROR_CODES
    codes = tuple(code.strip() for code in raw.split(",") if code.strip())
    return codes or DEFAULT_SESSION_ERROR_CODES


def parser() -> argparse.ArgumentParser:
    result = argparse.ArgumentParser(
        description="Expose AWS PaaS capability configurations as dynamic MCP tools."
    )
    result.add_argument("--profile", choices=["default", "business", "app-admin", "inspect"], default="default")
    result.add_argument("--remote", metavar="NAME", help="Named AWS 7 app-admin target")
    result.add_argument("--aws-url", default=os.getenv("AWS_MCP_GATEWAY_URL"))
    result.add_argument(
        "--request-mode",
        choices=["cmd", "gateway"],
        default=os.getenv("AWS_MCP_REQUEST_MODE", "cmd"),
        help="BPM cmd transport (recommended) or legacy /capabilities + /execute",
    )
    result.add_argument(
        "--cmd-path",
        default=os.getenv("AWS_MCP_CMD_PATH", "/r/jd"),
        help="BPM cmd endpoint path",
    )
    result.add_argument(
        "--cmd-method",
        choices=["GET", "POST", "get", "post"],
        default=os.getenv("AWS_MCP_CMD_METHOD", "POST"),
        help="HTTP method used for BPM cmd requests",
    )
    result.add_argument(
        "--capabilities-cmd",
        default=os.getenv(
            "AWS_MCP_CAPABILITIES_CMD",
            "com.awspaas.user.apps.tools.mcpserver_capabilities",
        ),
    )
    result.add_argument(
        "--execute-cmd",
        default=os.getenv(
            "AWS_MCP_EXECUTE_CMD",
            "com.awspaas.user.apps.tools.mcpserver_execute",
        ),
    )
    result.add_argument(
        "--sid",
        default=os.getenv("AWS_MCP_SID"),
        help="BPM session id for cmd requests; do not put it in logs",
    )
    result.add_argument(
        "--sid-url",
        default=os.getenv("AWS_MCP_SID_URL"),
        help="session service URL; enables automatic SID acquisition and renewal",
    )
    result.add_argument(
        "--sid-type",
        choices=["frontend", "backend", "bootstrap"],
        default=os.getenv("AWS_MCP_SID_TYPE", "frontend"),
    )
    result.add_argument("--sid-user-id", default=os.getenv("AWS_MCP_SID_USER_ID"))
    result.add_argument("--sid-basic-user", default=os.getenv("AWS_MCP_SID_BASIC_USER"))
    result.add_argument("--sid-basic-password", default=os.getenv("AWS_MCP_SID_BASIC_PASSWORD"))
    result.add_argument(
        "--sid-bootstrap-secret",
        default=os.getenv("AWS_MCP_SID_BOOTSTRAP_SECRET"),
        help="HMAC secret shared with the platform bootstrap SID command",
    )
    result.add_argument(
        "--sid-bootstrap-cmd",
        default=os.getenv(
            "AWS_MCP_SID_BOOTSTRAP_CMD",
            "com.awspaas.user.apps.tools.mcpserver_bootstrapSid",
        ),
    )
    result.add_argument(
        "--sid-session-error-codes",
        default=os.getenv("AWS_MCP_SID_SESSION_ERROR_CODES"),
        help="comma separated error codes that mean the SID expired",
    )
    result.add_argument(
        "--transport",
        choices=["stdio", "streamable-http"],
        default=os.getenv("MCP_TRANSPORT", "streamable-http"),
    )
    result.add_argument("--host", default=os.getenv("MCP_HOST", "127.0.0.1"))
    result.add_argument("--port", type=int, default=int(os.getenv("MCP_PORT", "8000")))
    result.add_argument("--refresh-seconds", type=float, default=float(os.getenv("MCP_REFRESH_SECONDS", "30")))
    result.add_argument("--allowed-host", action="append", default=[])
    result.add_argument("--allowed-origin", action="append", default=[])
    result.add_argument("--allow-unauthenticated", action="store_true")
    result.add_argument("--log-level", default=os.getenv("LOG_LEVEL", "INFO"))
    return result


def is_loopback(host: str) -> bool:
    if host == "localhost":
        return True
    try:
        return ipaddress.ip_address(host).is_loopback
    except ValueError:
        return False


def build_server(args: argparse.Namespace) -> DynamicMcpServer:
    if args.remote is not None and (args.profile != 'app-admin' or args.aws_url):
        raise SystemExit('--remote requires app-admin without an AWS URL override')
    if args.profile == 'inspect':
        if args.transport != 'stdio':
            raise SystemExit('inspect requires a dedicated local stdio process')
        if args.aws_url and args.aws_url.rstrip('/') == 'http://127.0.0.1:8088/portal':
            if (any(os.getenv(k) for k in ADMIN_ENV) or args.sid or args.sid_url or args.sid_type != 'bootstrap'
                    or not args.sid_bootstrap_secret or args.cmd_path != '/r/jd' or args.cmd_method.upper() != 'POST'):
                raise SystemExit('6.3GA inspect requires a separate local bootstrap configuration')
            gateway = ProfileGateway(GatewaySettings('http://127.0.0.1:8088/portal', sid_type='bootstrap',
                                     sid_bootstrap_secret=args.sid_bootstrap_secret), profile='inspect')
        else:
            if args.sid_type == 'bootstrap' or args.sid_bootstrap_secret or args.sid_url:
                raise SystemExit('7 inspect requires a separate local administrator process')
            try:
                gateway = local_inspect(args.aws_url, ordinary_sid=args.sid)
            except ValueError as exc:
                raise SystemExit(str(exc)) from None
        return DynamicMcpServer(gateway, ServerSettings(transport='stdio', refresh_seconds=max(args.refresh_seconds, 1.0)))
    if args.profile == "app-admin":
        if args.transport != "stdio":
            raise SystemExit("app-admin requires a dedicated stdio process")
        try:
            gateway = (remote_admin(args.remote, profile='app-admin', timeout=320, ordinary_sid=args.sid)
                       if args.remote is not None else local_app_admin(args.aws_url, ordinary_sid=args.sid))
        except ValueError as exc:
            raise SystemExit(str(exc)) from None
        return DynamicMcpServer(gateway, ServerSettings(transport="stdio", refresh_seconds=max(args.refresh_seconds, 1.0)))
    if args.profile == "business" and (any(os.getenv(key) for key in ADMIN_ENV) or
            any(v for k,v in os.environ.items() if k.startswith('AWS_MCP_REMOTE_') and k.endswith(('_ADMIN_SID', '_ADMIN_USER', '_ADMIN_PASSWORD', '_ADMIN_KEYCHAIN')))):
        raise SystemExit("Do not inject administrator credentials into the business process")
    if args.profile == "business" and (args.request_mode != "cmd" or args.sid_type != "bootstrap"
                                       or args.sid or args.sid_url or not args.sid_bootstrap_secret
                                       or args.cmd_method.upper() != "POST"):
        raise SystemExit("business requires POST cmd with dedicated bootstrap credentials only")
    aws_url = args.aws_url
    if not aws_url:
        if args.transport == "stdio" or not sys.stdin.isatty():
            raise SystemExit("--aws-url or AWS_MCP_GATEWAY_URL is required")
        aws_url = input("AWS MCP 网关地址前缀: ").strip()
    if not aws_url:
        raise SystemExit("AWS MCP 网关地址不能为空")

    server_token = os.getenv("MCP_SERVER_TOKEN")
    if (
        args.transport == "streamable-http"
        and not is_loopback(args.host)
        and not server_token
        and not args.allow_unauthenticated
    ):
        raise SystemExit(
            "Refusing unauthenticated non-loopback binding. Set MCP_SERVER_TOKEN "
            "or pass --allow-unauthenticated explicitly."
        )

    gateway_settings = GatewaySettings(
        base_url=aws_url,
        token=os.getenv("AWS_MCP_TOKEN"),
        request_mode=args.request_mode,
        cmd_path=args.cmd_path,
        cmd_method=args.cmd_method,
        capabilities_cmd=args.capabilities_cmd,
        execute_cmd=args.execute_cmd,
        sid=args.sid,
        sid_url=args.sid_url,
        sid_type=args.sid_type,
        sid_user_id=args.sid_user_id,
        sid_basic_user=args.sid_basic_user,
        sid_basic_password=args.sid_basic_password,
        sid_bootstrap_secret=args.sid_bootstrap_secret,
        sid_bootstrap_cmd=args.sid_bootstrap_cmd,
        sid_session_error_codes=_session_error_codes(args.sid_session_error_codes),
        timeout_seconds=float(os.getenv("AWS_MCP_TIMEOUT", "20")),
        verify_tls=env_bool("AWS_MCP_VERIFY_TLS", True),
    )
    if args.profile == "business":
        gateway = ProfileGateway(gateway_settings, profile="business")
    else:
        gateway = AwsGatewayClient(gateway_settings)
    settings = ServerSettings(
        transport=args.transport,
        host=args.host,
        port=args.port,
        refresh_seconds=max(args.refresh_seconds, 1.0),
        server_token=server_token,
        allowed_hosts=args.allowed_host,
        allowed_origins=args.allowed_origin,
    )
    return DynamicMcpServer(gateway, settings)


def main() -> None:
    args = parser().parse_args()
    logging.basicConfig(
        level=getattr(logging, args.log_level.upper(), logging.INFO),
        format="%(asctime)s %(levelname)s %(name)s: %(message)s",
        stream=sys.stderr,
    )
    server = build_server(args)
    if args.transport == "stdio":
        asyncio.run(server.run_stdio())
        return

    print(f"MCP endpoint: http://{args.host}:{args.port}/mcp", file=sys.stderr)
    print(f"Health check: http://{args.host}:{args.port}/health", file=sys.stderr)
    uvicorn.run(
        server.create_http_app(),
        host=args.host,
        port=args.port,
        log_level=args.log_level.lower(),
    )


if __name__ == "__main__":
    main()
