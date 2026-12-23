from __future__ import annotations

from dataclasses import dataclass, field
from typing import Any
from urllib.parse import urlsplit
import asyncio
import base64
import hashlib
import hmac
import json
import secrets
import time
import uuid

import httpx

from .models import CapabilitySnapshot


# AWS 的 cmd 通道在会话失效时返回 HTTP 200 + result=error，errorCode 是
# UNAUTHENTICATED 或 401/403，而不是常见的英文会话常量。
DEFAULT_SESSION_ERROR_CODES: tuple[str, ...] = (
    "INVALID_SESSION",
    "SESSION_INVALID",
    "SESSION_EXPIRED",
    "SESSION_TIMEOUT",
    "NOT_LOGIN",
    "UNAUTHENTICATED",
    "401",
    "403",
)


class AwsGatewayError(RuntimeError):
    """A safe, user-facing AWS gateway error."""

    def __init__(
        self,
        message: str,
        *,
        status_code: int | None = None,
        error_code: str | None = None,
    ) -> None:
        super().__init__(message)
        self.status_code = status_code
        self.error_code = error_code


@dataclass(frozen=True, slots=True)
class GatewaySettings:
    base_url: str
    token: str | None = field(default=None, repr=False)
    timeout_seconds: float = 20.0
    verify_tls: bool = True
    request_mode: str = "cmd"
    cmd_path: str = "/r/jd"
    cmd_method: str = "POST"
    capabilities_cmd: str = "com.awspaas.user.apps.tools.mcpserver_capabilities"
    execute_cmd: str = "com.awspaas.user.apps.tools.mcpserver_execute"
    sid: str | None = field(default=None, repr=False)
    sid_url: str | None = None
    sid_type: str = "frontend"
    sid_user_id: str | None = None
    sid_basic_user: str | None = None
    sid_basic_password: str | None = field(default=None, repr=False)
    sid_session_error_codes: tuple[str, ...] = DEFAULT_SESSION_ERROR_CODES
    # 无会话引导：与平台 conf/mcp-sid-bootstrap.properties 共享同一 HMAC 密钥。
    sid_bootstrap_secret: str | None = field(default=None, repr=False)
    sid_bootstrap_cmd: str = "com.awspaas.user.apps.tools.mcpserver_bootstrapSid"
    sid_bootstrap_destroy_on_close: bool = True

    def __post_init__(self) -> None:
        base_url = self.base_url.rstrip("/")
        parsed = urlsplit(base_url)
        if parsed.scheme not in {"http", "https"} or not parsed.netloc:
            raise ValueError("AWS gateway URL must be an absolute http(s) URL")
        if self.request_mode not in {"cmd", "gateway"}:
            raise ValueError("request_mode must be 'cmd' or 'gateway'")
        if not self.cmd_path.startswith("/"):
            raise ValueError("cmd_path must start with '/'")
        cmd_method = self.cmd_method.upper()
        if cmd_method not in {"GET", "POST"}:
            raise ValueError("cmd_method must be GET or POST")
        for name, value in {
            "capabilities_cmd": self.capabilities_cmd,
            "execute_cmd": self.execute_cmd,
        }.items():
            if not value or any(char.isspace() for char in value):
                raise ValueError(f"{name} must be a non-empty command name")
        sid_type = self.sid_type.strip().lower()
        if sid_type not in {"frontend", "backend", "bootstrap"}:
            raise ValueError("sid_type must be 'frontend', 'backend' or 'bootstrap'")
        if sid_type == "bootstrap":
            if not self.sid_bootstrap_secret:
                raise ValueError("sid_bootstrap_secret is required for a bootstrap SID")
        if self.sid_bootstrap_cmd and any(
            char.isspace() for char in self.sid_bootstrap_cmd
        ):
            raise ValueError("sid_bootstrap_cmd must not contain whitespace")
        if self.sid_url:
            sid_url = self.sid_url.strip()
            sid_parsed = urlsplit(sid_url)
            if sid_parsed.scheme not in {"http", "https"} or not sid_parsed.netloc:
                raise ValueError("sid_url must be an absolute http(s) URL")
            if not self.sid_basic_user or not self.sid_basic_password:
                raise ValueError(
                    "sid_basic_user and sid_basic_password are required with sid_url"
                )
            if sid_type == "frontend" and not self.sid_user_id:
                raise ValueError("sid_user_id is required for a frontend SID")
            object.__setattr__(self, "sid_url", sid_url)
        normalized_codes = tuple(
            code.strip().upper()
            for code in self.sid_session_error_codes
            if code and code.strip()
        )
        object.__setattr__(self, "base_url", base_url)
        object.__setattr__(self, "cmd_path", "/" + self.cmd_path.lstrip("/"))
        object.__setattr__(self, "cmd_method", cmd_method)
        object.__setattr__(self, "sid_type", sid_type)
        object.__setattr__(self, "sid_session_error_codes", normalized_codes)


class AwsGatewayClient:
    def __init__(
        self,
        settings: GatewaySettings,
        *,
        transport: httpx.AsyncBaseTransport | None = None,
        trust_env: bool = True,
    ) -> None:
        self.settings = settings
        self._sid = settings.sid
        self._sid_lock = asyncio.Lock()
        self._bootstrap_minted = False
        headers = {"Accept": "application/json"}
        if settings.token:
            headers["Authorization"] = f"Bearer {settings.token}"
        self._client = httpx.AsyncClient(
            headers=headers,
            timeout=settings.timeout_seconds,
            verify=settings.verify_tls,
            transport=transport,
            trust_env=trust_env,
        )

    async def close(self) -> None:
        await self._destroy_bootstrap_sid()
        await self._client.aclose()

    async def fetch_capabilities(self) -> CapabilitySnapshot:
        if self.settings.request_mode == "cmd":
            payload = await self._request_cmd(
                self.settings.capabilities_cmd,
                {"requestId": str(uuid.uuid4())},
            )
        else:
            payload = await self._request("GET", "/capabilities")
        return CapabilitySnapshot.from_payload(payload)

    async def execute(
        self,
        *,
        action_code: str,
        version: str,
        arguments: dict[str, Any],
    ) -> Any:
        request_id = str(uuid.uuid4())
        body = {
            "actionCode": action_code,
            "version": version,
            "requestId": request_id,
            "idempotencyKey": request_id,
            "payload": arguments,
        }
        if self.settings.request_mode == "cmd":
            return await self._request_cmd(
                self.settings.execute_cmd,
                {
                    "actionCode": action_code,
                    "version": version,
                    "requestId": request_id,
                    "idempotencyKey": request_id,
                    # AWS cmd RequestParams are string-valued. The BPM
                    # controller should parse this JSON payload server-side.
                    # 平台会去掉 payload 里的空白；把字符串内的空格转成 \u0020，
                    # JSON 解析后仍是空格，避免标题/标签被压掉。
                    "payload": json.dumps(
                        arguments, ensure_ascii=False, separators=(",", ":")
                    ).replace(" ", "\\u0020"),
                },
            )
        return await self._request("POST", "/execute", json=body)

    async def _request_cmd(self, command: str, params: dict[str, Any]) -> Any:
        sid = await self._get_sid()
        form = self._build_cmd_form(command, params, sid)
        try:
            return await self._send_cmd_form(form)
        except AwsGatewayError as exc:
            if not self._can_auto_sid() or not self._is_session_error(exc):
                raise

        sid = await self._refresh_sid(stale_sid=sid)
        form = self._build_cmd_form(command, params, sid)
        return await self._send_cmd_form(form)

    @staticmethod
    def _build_cmd_form(
        command: str,
        params: dict[str, Any],
        sid: str | None,
    ) -> dict[str, str]:
        form: dict[str, str] = {"cmd": command}
        if sid:
            form["sid"] = sid
        for key, value in params.items():
            if value is None:
                continue
            form[key] = str(value)
        return form

    async def _send_cmd_form(self, form: dict[str, str]) -> Any:
        if self.settings.cmd_method == "GET":
            return await self._request("GET", self.settings.cmd_path, params=form)
        return await self._request("POST", self.settings.cmd_path, data=form)

    async def _get_sid(self) -> str | None:
        if self._sid:
            return self._sid
        if not self._can_auto_sid():
            return None
        return await self._refresh_sid(stale_sid=None)

    def _can_auto_sid(self) -> bool:
        return bool(
            self.settings.sid_url or self.settings.sid_type == "bootstrap"
        )

    async def _refresh_sid(self, *, stale_sid: str | None) -> str:
        async with self._sid_lock:
            if self._sid and self._sid != stale_sid:
                return self._sid
            self._sid = await self._issue_sid()
            return self._sid

    async def _issue_sid(self) -> str:
        if self.settings.sid_type == "bootstrap":
            return await self._issue_bootstrap_sid()
        if not self.settings.sid_url:
            raise AwsGatewayError("automatic BPM session acquisition is not configured")

        payload: dict[str, str] = {"type": self.settings.sid_type}
        if self.settings.sid_type == "frontend":
            payload["userId"] = self.settings.sid_user_id or ""
        auth = httpx.BasicAuth(
            self.settings.sid_basic_user or "",
            self.settings.sid_basic_password or "",
        )
        try:
            response = await self._client.post(
                self.settings.sid_url,
                json=payload,
                auth=auth,
            )
            response.raise_for_status()
        except httpx.TimeoutException as exc:
            raise AwsGatewayError("BPM session service request timed out") from exc
        except httpx.HTTPStatusError as exc:
            raise AwsGatewayError(
                f"BPM session service returned HTTP {exc.response.status_code}",
                status_code=exc.response.status_code,
            ) from exc
        except httpx.HTTPError as exc:
            raise AwsGatewayError("cannot reach BPM session service") from exc

        try:
            body = response.json()
        except ValueError as exc:
            raise AwsGatewayError("BPM session service returned non-JSON content") from exc
        sid = self._extract_sid(body)
        if not sid:
            raise AwsGatewayError("BPM session service response does not contain sid")
        return sid

    @staticmethod
    def _extract_sid(body: Any) -> str | None:
        if not isinstance(body, dict):
            return None
        if body.get("result") not in {None, "ok", "warning"}:
            message = str(
                body.get("msg")
                or body.get("errorCode")
                or "BPM session service rejected the request"
            )
            raise AwsGatewayError(message[:500])
        if body.get("success") is False:
            raise AwsGatewayError("BPM session service rejected the request")

        data = body.get("data") if isinstance(body.get("data"), dict) else body
        sid = data.get("sid") if isinstance(data, dict) else None
        if not isinstance(sid, str):
            return None
        sid = sid.strip()
        return sid or None

    def _is_session_error(self, error: AwsGatewayError) -> bool:
        if error.status_code in {401, 403}:
            return True
        code = (error.error_code or "").strip().upper()
        return bool(code and code in self.settings.sid_session_error_codes)

    async def _issue_bootstrap_sid(self) -> str:
        """用 HMAC 向平台换一个后台短时 SID；SID 不写日志。"""
        result = await self._send_bootstrap({"action": "mint"})
        sid = result.get("sid") if isinstance(result, dict) else None
        if not isinstance(sid, str) or not sid.strip():
            raise AwsGatewayError("bootstrap SID response does not contain sid")
        self._bootstrap_minted = True
        return sid.strip()

    async def _send_bootstrap(self, payload: dict[str, Any]) -> Any:
        cmd = self.settings.sid_bootstrap_cmd
        # 平台会在进入 Controller 前去空白，payload 必须是紧凑 JSON。
        body = json.dumps(payload, ensure_ascii=False, separators=(",", ":"))
        timestamp = str(int(time.time()))
        nonce = secrets.token_urlsafe(24)
        canonical = (
            f"{cmd}\n{timestamp}\n{nonce}\n"
            f"{hashlib.sha256(body.encode()).hexdigest()}"
        )
        signature = base64.urlsafe_b64encode(
            hmac.new(
                (self.settings.sid_bootstrap_secret or "").encode(),
                canonical.encode(),
                hashlib.sha256,
            ).digest()
        ).decode().rstrip("=")
        form = {
            "cmd": cmd,
            "payload": body,
            "mcpTimestamp": timestamp,
            "mcpNonce": nonce,
            "mcpSignature": signature,
            # 平台会把这个参数替换成真实来源 IP，传值只是为了兼容旧版本。
            "clientIp": "127.0.0.1",
        }
        return await self._send_cmd_form(form)

    async def _destroy_bootstrap_sid(self) -> None:
        if (
            self.settings.sid_type != "bootstrap"
            or not self._bootstrap_minted
            or not self._sid
            or not self.settings.sid_bootstrap_destroy_on_close
        ):
            return
        try:
            await self._send_bootstrap({"action": "destroy", "targetSid": self._sid})
        except Exception:
            # 销毁是尽力而为；会话仍按服务账号的 sessionTime 过期。
            pass
        finally:
            self._bootstrap_minted = False

    async def _request(self, method: str, path: str, **kwargs: Any) -> Any:
        url = f"{self.settings.base_url}{path}"
        try:
            response = await self._client.request(method, url, **kwargs)
            response.raise_for_status()
        except httpx.TimeoutException as exc:
            raise AwsGatewayError("AWS gateway request timed out") from exc
        except httpx.HTTPStatusError as exc:
            raise AwsGatewayError(
                f"AWS gateway returned HTTP {exc.response.status_code}",
                status_code=exc.response.status_code,
            ) from exc
        except httpx.HTTPError as exc:
            raise AwsGatewayError(f"cannot reach AWS gateway: {exc}") from exc

        try:
            body = response.json()
        except ValueError as exc:
            raise AwsGatewayError("AWS gateway returned non-JSON content") from exc

        return self._unwrap_response(body)

    @staticmethod
    def _unwrap_response(body: Any) -> Any:
        if not isinstance(body, dict):
            raise AwsGatewayError("AWS gateway response must be a JSON object")

        # AWS ResponseObject uses result=ok|warning|error and puts values in data.
        if "result" in body:
            if body.get("result") not in {"ok", "warning"}:
                error_code = str(body.get("errorCode") or "").strip() or None
                message = str(
                    body.get("msg")
                    or error_code
                    or "AWS gateway rejected the request"
                )
                raise AwsGatewayError(message[:500], error_code=error_code)
            return body.get("data", {})

        if body.get("success") is False:
            error = body.get("error")
            if isinstance(error, dict):
                message = str(error.get("message") or error.get("code") or "request failed")
            else:
                message = str(error or "request failed")
            error_code = None
            if isinstance(error, dict):
                raw_code = error.get("code")
                error_code = str(raw_code).strip() if raw_code else None
            raise AwsGatewayError(message[:500], error_code=error_code)

        if body.get("success") is True and "data" in body:
            return body["data"]
        return body
