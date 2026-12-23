from __future__ import annotations

import asyncio
import unittest

import httpx

from aws_dynamic_mcp.aws_gateway import AwsGatewayClient, AwsGatewayError, GatewaySettings


class AwsGatewayClientTests(unittest.TestCase):
    def test_fetch_and_execute_contract(self) -> None:
        requests: list[httpx.Request] = []

        def handler(request: httpx.Request) -> httpx.Response:
            requests.append(request)
            if request.url.path.endswith("/capabilities"):
                return httpx.Response(
                    200,
                    json={
                        "result": "ok",
                        "data": {
                            "version": "v1",
                            "capabilities": [
                                {
                                    "actionCode": "task.list",
                                    "toolName": "list_my_tasks",
                                    "description": "List tasks",
                                    "inputSchema": {"type": "object"},
                                }
                            ],
                        },
                    },
                )
            return httpx.Response(200, json={"success": True, "data": {"total": 0}})

        async def run() -> None:
            client = AwsGatewayClient(
                GatewaySettings(
                    "https://aws.example/mcp-gateway",
                    token="secret",
                    request_mode="gateway",
                ),
                transport=httpx.MockTransport(handler),
            )
            snapshot = await client.fetch_capabilities()
            result = await client.execute(
                action_code="task.list", version="1", arguments={"page": 1}
            )
            await client.close()

            self.assertEqual(snapshot.version, "v1")
            self.assertEqual(result, {"total": 0})
            self.assertEqual(requests[0].headers["authorization"], "Bearer secret")
            self.assertEqual(requests[1].url.path, "/mcp-gateway/execute")
            body = __import__("json").loads(requests[1].content)
            self.assertEqual(body["actionCode"], "task.list")
            self.assertEqual(body["payload"], {"page": 1})
            self.assertEqual(body["requestId"], body["idempotencyKey"])

        asyncio.run(run())

    def test_rejects_aws_error_envelope(self) -> None:
        def handler(_request: httpx.Request) -> httpx.Response:
            return httpx.Response(200, json={"result": "error", "msg": "无权访问"})

        async def run() -> None:
            client = AwsGatewayClient(
                GatewaySettings("https://aws.example/gateway", request_mode="gateway"),
                transport=httpx.MockTransport(handler),
            )
            with self.assertRaisesRegex(AwsGatewayError, "无权访问"):
                await client.fetch_capabilities()
            await client.close()

        asyncio.run(run())

    def test_cmd_transport_gets_jd_endpoint_and_serializes_payload(self) -> None:
        requests: list[httpx.Request] = []

        def handler(request: httpx.Request) -> httpx.Response:
            from urllib.parse import parse_qs

            requests.append(request)
            form = {
                key: values[0]
                for key, values in parse_qs(request.content.decode("utf-8")).items()
            }
            if form["cmd"] == "com.example.mcp_capabilities":
                return httpx.Response(
                    200,
                    json={
                        "result": "ok",
                        "data": {
                            "version": "v2",
                            "capabilities": [
                                {
                                    "actionCode": "task.list",
                                    "toolName": "list_tasks",
                                    "description": "List tasks",
                                    "inputSchema": {"type": "object"},
                                }
                            ],
                        },
                    },
                )
            self.assertEqual(form["cmd"], "com.example.mcp_execute")
            self.assertEqual(form["sid"], "sid-1")
            self.assertEqual(__import__("json").loads(form["payload"]), {"page": "1"})
            return httpx.Response(200, json={"result": "ok", "data": {"items": []}})

        async def run() -> None:
            client = AwsGatewayClient(
                GatewaySettings(
                    "https://aws.example/bpm",
                    request_mode="cmd",
                    cmd_method="POST",
                    capabilities_cmd="com.example.mcp_capabilities",
                    execute_cmd="com.example.mcp_execute",
                    sid="sid-1",
                ),
                transport=httpx.MockTransport(handler),
            )
            snapshot = await client.fetch_capabilities()
            result = await client.execute(
                action_code="task.list", version="1", arguments={"page": "1"}
            )
            await client.close()
            self.assertEqual(snapshot.version, "v2")
            self.assertEqual(result, {"items": []})
            self.assertEqual(requests[0].method, "POST")
            self.assertEqual(requests[0].url.path, "/bpm/r/jd")
            self.assertTrue(
                requests[0]
                .headers["content-type"]
                .startswith("application/x-www-form-urlencoded")
            )

        asyncio.run(run())


if __name__ == "__main__":
    unittest.main()


class SessionRenewalTests(unittest.TestCase):
    def test_cmd_session_error_renews_sid_and_retries(self) -> None:
        calls: list[httpx.Request] = []

        def handler(request: httpx.Request) -> httpx.Response:
            calls.append(request)
            if request.url.path == "/session":
                return httpx.Response(
                    200, json={"result": "ok", "data": {"sid": "fresh-sid"}}
                )
            form = __import__("urllib.parse", fromlist=["parse_qs"]).parse_qs(
                request.content.decode()
            )
            if form.get("sid", [""])[0] == "stale-sid":
                return httpx.Response(
                    200,
                    json={
                        "result": "error",
                        "msg": "用户会话已失效，请重新登录",
                        "errorCode": "UNAUTHENTICATED",
                    },
                )
            return httpx.Response(200, json={"result": "ok", "data": {"ok": True}})

        async def run() -> dict:
            client = AwsGatewayClient(
                GatewaySettings(
                    base_url="https://aws.example",
                    request_mode="cmd",
                    sid="stale-sid",
                    sid_url="https://aws.example/session",
                    sid_user_id="admin",
                    sid_basic_user="svc",
                    sid_basic_password="secret",
                ),
                transport=httpx.MockTransport(handler),
            )
            try:
                return await client.execute(
                    action_code="task.list.mine", version="1", arguments={}
                )
            finally:
                await client.close()

        result = asyncio.run(run())

        self.assertEqual(result, {"ok": True})
        self.assertEqual(len(calls), 3)
        self.assertEqual(calls[1].url.path, "/session")
        form = __import__("urllib.parse", fromlist=["parse_qs"]).parse_qs(
            calls[2].content.decode()
        )
        self.assertEqual(form["sid"][0], "fresh-sid")

    def test_cli_wires_sid_refresh_settings(self) -> None:
        from aws_dynamic_mcp.cli import parser

        args = parser().parse_args(
            [
                "--aws-url",
                "https://aws.example",
                "--sid-url",
                "https://aws.example/session",
                "--sid-user-id",
                "admin",
                "--sid-basic-user",
                "svc",
                "--sid-basic-password",
                "secret",
                "--sid-session-error-codes",
                "UNAUTHENTICATED, CUSTOM_EXPIRED",
            ]
        )

        self.assertEqual(args.sid_url, "https://aws.example/session")
        self.assertEqual(args.sid_user_id, "admin")
        self.assertEqual(args.sid_basic_user, "svc")
        self.assertEqual(args.sid_basic_password, "secret")

        from aws_dynamic_mcp.cli import _session_error_codes

        self.assertEqual(
            _session_error_codes(args.sid_session_error_codes),
            ("UNAUTHENTICATED", "CUSTOM_EXPIRED"),
        )


class BootstrapSidTests(unittest.TestCase):
    SECRET = "0123456789abcdef0123456789abcdef"

    @staticmethod
    def _form(request: httpx.Request) -> dict[str, list[str]]:
        import urllib.parse

        return urllib.parse.parse_qs(request.content.decode())

    def test_bootstrap_mints_sid_and_uses_it(self) -> None:
        calls: list[httpx.Request] = []

        def handler(request: httpx.Request) -> httpx.Response:
            calls.append(request)
            form = self._form(request)
            if form.get("cmd", [""])[0].endswith("bootstrapSid"):
                self.assertNotIn("sid", form)
                self.assertEqual(form["payload"][0], '{"action":"mint"}')
                return httpx.Response(
                    200,
                    json={"result": "ok", "data": {"sid": "boot-sid", "scope": "A"}},
                )
            return httpx.Response(200, json={"result": "ok", "data": {"ok": True}})

        async def run() -> dict:
            client = AwsGatewayClient(
                GatewaySettings(
                    base_url="https://aws.example",
                    request_mode="cmd",
                    sid_type="bootstrap",
                    sid_bootstrap_secret=self.SECRET,
                    sid_bootstrap_destroy_on_close=False,
                ),
                transport=httpx.MockTransport(handler),
            )
            try:
                return await client.execute(
                    action_code="task.list.mine", version="1", arguments={}
                )
            finally:
                await client.close()

        result = asyncio.run(run())

        self.assertEqual(result, {"ok": True})
        self.assertEqual(len(calls), 2)
        execute = self._form(calls[1])
        self.assertEqual(execute["sid"][0], "boot-sid")

    def test_bootstrap_renews_on_session_error_and_destroys(self) -> None:
        calls: list[httpx.Request] = []
        mints = 0

        def handler(request: httpx.Request) -> httpx.Response:
            nonlocal mints
            calls.append(request)
            form = self._form(request)
            if form.get("cmd", [""])[0].endswith("bootstrapSid"):
                payload = form["payload"][0]
                if payload == '{"action":"mint"}':
                    mints += 1
                    return httpx.Response(
                        200,
                        json={"result": "ok", "data": {"sid": f"boot-sid-{mints}"}},
                    )
                self.assertEqual(payload, '{"action":"destroy","targetSid":"boot-sid-2"}')
                return httpx.Response(200, json={"result": "ok", "data": {"destroyed": True}})
            if form.get("sid", [""])[0] == "boot-sid-1":
                return httpx.Response(
                    200,
                    json={
                        "result": "error",
                        "msg": "用户会话已失效，请重新登录",
                        "errorCode": "UNAUTHENTICATED",
                    },
                )
            return httpx.Response(200, json={"result": "ok", "data": {"ok": True}})

        async def run() -> dict:
            client = AwsGatewayClient(
                GatewaySettings(
                    base_url="https://aws.example",
                    request_mode="cmd",
                    sid_type="bootstrap",
                    sid_bootstrap_secret=self.SECRET,
                ),
                transport=httpx.MockTransport(handler),
            )
            try:
                return await client.execute(
                    action_code="task.list.mine", version="1", arguments={}
                )
            finally:
                await client.close()

        result = asyncio.run(run())

        self.assertEqual(result, {"ok": True})
        # mint(boot-sid-1) → execute(拒) → mint(boot-sid-2) → execute(ok) → destroy
        self.assertEqual(len(calls), 5)
        self.assertEqual(self._form(calls[3])["sid"][0], "boot-sid-2")

    def test_cli_wires_bootstrap_settings(self) -> None:
        from aws_dynamic_mcp.cli import parser

        args = parser().parse_args(
            [
                "--aws-url",
                "https://aws.example",
                "--sid-type",
                "bootstrap",
                "--sid-bootstrap-secret",
                self.SECRET,
            ]
        )

        self.assertEqual(args.sid_type, "bootstrap")
        self.assertEqual(args.sid_bootstrap_secret, self.SECRET)
        self.assertEqual(
            args.sid_bootstrap_cmd,
            "com.awspaas.user.apps.tools.mcpserver_bootstrapSid",
        )
