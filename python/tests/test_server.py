from __future__ import annotations

import asyncio
import json
import unittest

import httpx
from mcp.shared.memory import create_connected_server_and_client_session

from aws_dynamic_mcp.aws_gateway import AwsGatewayClient, GatewaySettings
from aws_dynamic_mcp.server import DynamicMcpServer, ServerSettings


class DynamicMcpServerTests(unittest.TestCase):
    def test_lists_and_calls_dynamic_tool_over_mcp(self) -> None:
        calls: list[dict] = []

        def handler(request: httpx.Request) -> httpx.Response:
            if request.url.path.endswith("/capabilities"):
                return httpx.Response(
                    200,
                    json={
                        "version": "v7",
                        "capabilities": [
                            {
                                "actionCode": "task.list.mine",
                                "toolName": "list_my_tasks",
                                "description": "List my tasks",
                                "version": "2",
                                "readOnly": True,
                                "inputSchema": {
                                    "type": "object",
                                    "properties": {
                                        "page": {"type": "integer", "minimum": 1}
                                    },
                                    "required": ["page"],
                                    "additionalProperties": False,
                                },
                                "outputSchema": {
                                    "type": "object",
                                    "properties": {"total": {"type": "integer"}},
                                    "required": ["total"],
                                },
                            }
                        ],
                    },
                )
            calls.append(json.loads(request.content))
            return httpx.Response(200, json={"success": True, "data": {"total": 3}})

        async def run() -> None:
            gateway = AwsGatewayClient(
                GatewaySettings("https://aws.example/gateway", request_mode="gateway"),
                transport=httpx.MockTransport(handler),
            )
            dynamic = DynamicMcpServer(gateway, ServerSettings(refresh_seconds=3600))
            await dynamic.refresh(notify=False)

            async with create_connected_server_and_client_session(dynamic.server) as session:
                listed = await session.list_tools()
                names = [tool.name for tool in listed.tools]
                self.assertEqual(names, ["aws_gateway_status", "list_my_tasks"])
                tool = listed.tools[1]
                self.assertEqual(tool.inputSchema["required"], ["page"])
                self.assertTrue(tool.annotations.readOnlyHint)

                result = await session.call_tool("list_my_tasks", {"page": 1})
                self.assertFalse(result.isError)
                self.assertEqual(result.structuredContent, {"total": 3})

            self.assertEqual(calls[0]["actionCode"], "task.list.mine")
            self.assertEqual(calls[0]["version"], "2")
            self.assertEqual(calls[0]["payload"], {"page": 1})
            await gateway.close()

        asyncio.run(run())

    def test_mcp_input_schema_rejects_invalid_arguments(self) -> None:
        def handler(request: httpx.Request) -> httpx.Response:
            if request.url.path.endswith("/capabilities"):
                return httpx.Response(
                    200,
                    json={
                        "version": "v1",
                        "capabilities": [
                            {
                                "actionCode": "process.status",
                                "toolName": "get_process_status",
                                "description": "Get process status",
                                "inputSchema": {
                                    "type": "object",
                                    "properties": {"processId": {"type": "string"}},
                                    "required": ["processId"],
                                    "additionalProperties": False,
                                },
                            }
                        ],
                    },
                )
            raise AssertionError("execute must not be called for invalid input")

        async def run() -> None:
            gateway = AwsGatewayClient(
                GatewaySettings("https://aws.example/gateway", request_mode="gateway"),
                transport=httpx.MockTransport(handler),
            )
            dynamic = DynamicMcpServer(gateway, ServerSettings(refresh_seconds=3600))
            await dynamic.refresh(notify=False)
            async with create_connected_server_and_client_session(dynamic.server) as session:
                result = await session.call_tool("get_process_status", {})
                self.assertTrue(result.isError)
                self.assertIn("processId", result.content[0].text)
            await gateway.close()

        asyncio.run(run())


if __name__ == "__main__":
    unittest.main()
