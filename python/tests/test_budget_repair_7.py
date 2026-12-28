import sys
from pathlib import Path
from unittest import IsolatedAsyncioTestCase
from unittest.mock import patch
from types import SimpleNamespace
from tempfile import TemporaryDirectory

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "examples"))
import budget_repair_7 as repair


class RepairTests(IsolatedAsyncioTestCase):
    def test_explicit_confirmation(self):
        ticket = "00000000-0000-0000-0000-000000000001"
        self.assertEqual(repair.request("p"), dict(action="preview", parentId="p"))
        for args in [
            ("",),
            ("p", ticket),
            ("p", ticket, "wait"),
            ("p", ticket, "wait", "YES"),
            ("p", "bad", "wait", "REPAIR_ONE"),
        ]:
            with self.assertRaises(ValueError):
                repair.request(*args)
        self.assertEqual(repair.request("p", ticket, "wait", "REPAIR_ONE")["action"], "apply")

    async def test_preview_only_default(self):
        p = SimpleNamespace(app="demo", instance=(), state={"deployed": "jar"})
        with patch.object(repair, "bind", return_value=p):
            for enabled in (False, True):
                tools = await repair.server(Path("."), enabled).list_tools()
                self.assertEqual(len(tools), 1 + int(enabled))
                self.assertTrue(tools[0].annotations.readOnlyHint)
                if enabled:
                    self.assertTrue(tools[1].annotations.destructiveHint)

    def test_included_only_in_durable(self):
        with TemporaryDirectory() as tmp:
            for template in ("annual-budget", "annual-budget-durable"):
                root = Path(tmp) / template
                repair.d.initialize(root, "com.awspaas.user.apps.repairtest", "预算", template)
                for cls in ("BudgetRepair", "RepairController"):
                    self.assertEqual(
                        len(list(root.rglob(cls + ".java"))), int(template.endswith("durable"))
                    )
