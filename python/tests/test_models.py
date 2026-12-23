from __future__ import annotations

import unittest

from aws_dynamic_mcp.models import CapabilityError, CapabilitySnapshot


class CapabilitySnapshotTests(unittest.TestCase):
    def test_parses_and_filters_capabilities(self) -> None:
        snapshot = CapabilitySnapshot.from_payload(
            {
                "version": "v2",
                "capabilities": [
                    {
                        "actionCode": "task.list",
                        "toolName": "list_my_tasks",
                        "description": "List tasks",
                        "enabled": True,
                        "readOnly": True,
                        "inputSchema": {
                            "type": "object",
                            "properties": {},
                            "additionalProperties": False,
                        },
                    },
                    {
                        "actionCode": "task.delete",
                        "toolName": "delete_task",
                        "description": "Disabled",
                        "enabled": False,
                        "inputSchema": {"type": "object"},
                    },
                ],
            }
        )
        self.assertEqual(snapshot.version, "v2")
        self.assertEqual([item.tool_name for item in snapshot.capabilities], ["list_my_tasks"])
        self.assertTrue(snapshot.capabilities[0].read_only)

    def test_rejects_duplicate_tool_names(self) -> None:
        item = {
            "actionCode": "task.list",
            "toolName": "same_name",
            "description": "List tasks",
            "inputSchema": {"type": "object"},
        }
        with self.assertRaisesRegex(CapabilityError, "duplicate toolName"):
            CapabilitySnapshot.from_payload(
                {
                    "version": "v1",
                    "capabilities": [item, {**item, "actionCode": "task.other"}],
                }
            )

    def test_rejects_invalid_schema(self) -> None:
        with self.assertRaisesRegex(CapabilityError, "must describe an object"):
            CapabilitySnapshot.from_payload(
                {
                    "capabilities": [
                        {
                            "actionCode": "bad",
                            "toolName": "bad_tool",
                            "description": "Bad schema",
                            "inputSchema": {"type": "string"},
                        }
                    ]
                }
            )

    def test_rejects_reserved_tool_name(self) -> None:
        with self.assertRaisesRegex(CapabilityError, "reserved"):
            CapabilitySnapshot.from_payload(
                {
                    "capabilities": [
                        {
                            "actionCode": "status",
                            "toolName": "aws_gateway_status",
                            "description": "Collision",
                            "inputSchema": {"type": "object"},
                        }
                    ]
                }
            )


if __name__ == "__main__":
    unittest.main()
