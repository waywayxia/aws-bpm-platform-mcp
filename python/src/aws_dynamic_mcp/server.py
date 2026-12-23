from __future__ import annotations

from contextlib import asynccontextmanager
from dataclasses import dataclass, field
from typing import Any, AsyncIterator
import asyncio
import hmac
import json
import logging
import weakref

import anyio
import mcp.server.stdio
import mcp.types as types
from mcp.server.lowlevel import NotificationOptions, Server
from mcp.server.streamable_http_manager import StreamableHTTPSessionManager
from mcp.server.transport_security import TransportSecuritySettings
from starlette.applications import Starlette
from starlette.requests import Request
from starlette.responses import JSONResponse, PlainTextResponse
from starlette.routing import Route

from . import __version__
from .aws_gateway import AwsGatewayClient
from .registry import CapabilityRegistry


logger = logging.getLogger(__name__)


@dataclass(slots=True)
class ServerSettings:
    transport: str = "streamable-http"
    host: str = "127.0.0.1"
    port: int = 8000
    mcp_path: str = "/mcp"
    refresh_seconds: float = 30.0
    server_token: str | None = None
    allowed_hosts: list[str] = field(default_factory=list)
    allowed_origins: list[str] = field(default_factory=list)


class SessionNotifier:
    def __init__(self) -> None:
        self._sessions: dict[int, weakref.ReferenceType[Any]] = {}

    def remember(self, session: Any) -> None:
        key = id(session)

        def remove(_reference: weakref.ReferenceType[Any]) -> None:
            self._sessions.pop(key, None)

        try:
            self._sessions[key] = weakref.ref(session, remove)
        except TypeError:
            logger.debug("MCP session does not support weak references")

    async def notify_tools_changed(self) -> None:
        for key, reference in list(self._sessions.items()):
            session = reference()
            if session is None:
                self._sessions.pop(key, None)
                continue
            try:
                await session.send_tool_list_changed()
            except Exception:
                logger.debug("Could not notify a disconnected MCP session", exc_info=True)
                self._sessions.pop(key, None)


class BearerAuthMiddleware:
    def __init__(self, app: Any, token: str | None) -> None:
        self.app = app
        self.token = token

    async def __call__(self, scope: dict[str, Any], receive: Any, send: Any) -> None:
        if not self.token or scope.get("type") != "http" or scope.get("path") == "/health":
            await self.app(scope, receive, send)
            return

        headers = {key.lower(): value for key, value in scope.get("headers", [])}
        supplied = headers.get(b"authorization", b"").decode("latin-1")
        expected = f"Bearer {self.token}"
        if not hmac.compare_digest(supplied, expected):
            response = PlainTextResponse("Unauthorized", status_code=401)
            await response(scope, receive, send)
            return
        await self.app(scope, receive, send)


class StreamableHttpEndpoint:
    def __init__(self, manager: StreamableHTTPSessionManager) -> None:
        self.manager = manager

    async def __call__(self, scope: Any, receive: Any, send: Any) -> None:
        await self.manager.handle_request(scope, receive, send)


class DynamicMcpServer:
    STATUS_TOOL = "aws_gateway_status"

    def __init__(
        self,
        gateway: AwsGatewayClient,
        settings: ServerSettings,
    ) -> None:
        self.gateway = gateway
        self.settings = settings
        self.registry = CapabilityRegistry(gateway)
        self.notifier = SessionNotifier()
        self.server = Server(
            "aws-dynamic-mcp",
            version=__version__,
            instructions=(
                "Use the specific AWS tools exposed by this server. Respect tool risk "
                "annotations and never invent action codes or parameters."
            ),
        )
        self._register_handlers()

    def _register_handlers(self) -> None:
        @self.server.list_tools()
        async def list_tools() -> list[types.Tool]:
            self.notifier.remember(self.server.request_context.session)
            tools = [self._status_tool()]
            tools.extend(self._to_mcp_tool(item) for item in self.registry.snapshot.capabilities)
            return tools

        @self.server.call_tool()
        async def call_tool(name: str, arguments: dict[str, Any]) -> Any:
            self.notifier.remember(self.server.request_context.session)
            if name == self.STATUS_TOOL:
                return self.status()

            capability = self.registry.get(name)
            if capability is None:
                raise ValueError(f"Unknown or disabled AWS tool: {name}")

            result = await self.gateway.execute(
                action_code=capability.action_code,
                version=capability.version,
                arguments=arguments,
            )
            if capability.output_schema is not None:
                if not isinstance(result, dict):
                    raise ValueError("AWS tool with outputSchema must return a JSON object")
                return result
            return [
                types.TextContent(
                    type="text",
                    text=json.dumps(result, ensure_ascii=False, indent=2),
                )
            ]

    def _status_tool(self) -> types.Tool:
        return types.Tool(
            name=self.STATUS_TOOL,
            description="检查 AWS 能力网关连接状态和当前已加载的能力版本。",
            inputSchema={"type": "object", "properties": {}, "additionalProperties": False},
            outputSchema={
                "type": "object",
                "properties": {
                    "connected": {"type": "boolean"},
                    "capabilityVersion": {"type": "string"},
                    "toolCount": {"type": "integer"},
                    "lastError": {"type": ["string", "null"]},
                },
                "required": ["connected", "capabilityVersion", "toolCount", "lastError"],
                "additionalProperties": False,
            },
            annotations=types.ToolAnnotations(
                readOnlyHint=True,
                destructiveHint=False,
                idempotentHint=True,
                openWorldHint=False,
            ),
        )

    @staticmethod
    def _to_mcp_tool(capability: Any) -> types.Tool:
        return types.Tool(
            name=capability.tool_name,
            description=capability.description,
            inputSchema=capability.input_schema,
            outputSchema=capability.output_schema,
            annotations=types.ToolAnnotations(
                readOnlyHint=capability.read_only,
                destructiveHint=capability.destructive,
                idempotentHint=capability.idempotent,
                openWorldHint=capability.open_world,
            ),
        )

    def status(self) -> dict[str, Any]:
        snapshot = self.registry.snapshot
        return {
            "connected": self.registry.last_error is None and snapshot.version != "unavailable",
            "capabilityVersion": snapshot.version,
            "toolCount": len(snapshot.capabilities),
            "lastError": self.registry.last_error,
        }

    async def refresh(self, *, notify: bool = True) -> bool:
        changed = await self.registry.refresh()
        if changed and notify:
            await self.notifier.notify_tools_changed()
        return changed

    async def try_initial_refresh(self) -> None:
        try:
            await self.refresh(notify=False)
        except Exception as exc:
            logger.warning("Initial AWS capability load failed: %s", exc)

    async def poll_capabilities(self) -> None:
        while True:
            await anyio.sleep(self.settings.refresh_seconds)
            try:
                await self.refresh()
            except Exception as exc:
                logger.warning("AWS capability refresh failed; keeping previous tools: %s", exc)

    async def run_stdio(self) -> None:
        await self.try_initial_refresh()
        try:
            async with anyio.create_task_group() as task_group:
                task_group.start_soon(self.poll_capabilities)
                async with mcp.server.stdio.stdio_server() as (read_stream, write_stream):
                    await self.server.run(
                        read_stream,
                        write_stream,
                        self.server.create_initialization_options(
                            notification_options=NotificationOptions(tools_changed=True),
                            experimental_capabilities={},
                        ),
                    )
                task_group.cancel_scope.cancel()
        finally:
            await self.gateway.close()

    def create_http_app(self) -> Starlette:
        allowed_hosts = self.settings.allowed_hosts or [
            "127.0.0.1:*",
            "localhost:*",
            "[::1]:*",
        ]
        manager = StreamableHTTPSessionManager(
            app=self.server,
            security_settings=TransportSecuritySettings(
                enable_dns_rebinding_protection=True,
                allowed_hosts=allowed_hosts,
                allowed_origins=self.settings.allowed_origins,
            ),
        )

        async def health(_request: Request) -> JSONResponse:
            return JSONResponse(self.status())

        async def reload_capabilities(_request: Request) -> JSONResponse:
            try:
                changed = await self.refresh()
            except Exception as exc:
                return JSONResponse({"ok": False, "error": str(exc)}, status_code=502)
            return JSONResponse({"ok": True, "changed": changed, **self.status()})

        @asynccontextmanager
        async def lifespan(_app: Starlette) -> AsyncIterator[None]:
            await self.try_initial_refresh()
            async with manager.run():
                async with anyio.create_task_group() as task_group:
                    task_group.start_soon(self.poll_capabilities)
                    yield
                    task_group.cancel_scope.cancel()
            await self.gateway.close()

        app = Starlette(
            routes=[
                Route("/health", health, methods=["GET"]),
                Route("/admin/reload", reload_capabilities, methods=["POST"]),
                Route(
                    self.settings.mcp_path,
                    StreamableHttpEndpoint(manager),
                    methods=["GET", "POST", "DELETE"],
                ),
            ],
            lifespan=lifespan,
        )
        return BearerAuthMiddleware(app, self.settings.server_token)  # type: ignore[return-value]
