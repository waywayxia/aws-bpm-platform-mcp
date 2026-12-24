from pathlib import Path
import sys
from unittest import TestCase
from tempfile import TemporaryDirectory

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "examples"))
import budget_status_7 as b
import delivery_7 as d


class BudgetStatusTests(TestCase):
    def setUp(self):
        self.row = dict(
            parentId="p",
            idempotencyKey="ROLLUP:p",
            state="DONE",
            updatedAt="2026-12-24T09:19:03Z",
            stateWrites=5,
            ended=True,
            exception=False,
            waiting=False,
            expected=3,
            completed=3,
            finishedChildren=3,
            linksValid=True,
            errorType="",
        )

    def test_filter(self):
        for params in [
            {},
            {"parentId": "a b"},
            {"state": "RETRY"},
            {"idempotencyKey": "ROLLUP:"},
            {"idempotencyKey": "ROLLUP:b", "parentId": "a"},
            {"state": "DONE", "limit": 51},
            {"state": "DONE", "limit": True},
        ]:
            with self.assertRaises(ValueError):
                b.filters(**params)
        self.assertEqual(b.filters("p", "ROLLUP:p", "DONE", 1)["limit"], 1)

    def test_status(self):
        self.assertEqual(b.assess(self.row), "ROLLUP_DONE")
        running = dict(
            self.row, state="RUNNING", waiting=True, ended=False, completed=1, finishedChildren=1
        )
        self.assertEqual(b.assess(running), "WAITING_FOR_CHILDREN")
        self.assertEqual(b.assess(dict(running, finishedChildren=2)), "CHECK_CHILDREN")
        self.assertEqual(b.assess(dict(running, linksValid=False)), "CHECK_CHILDREN")
        self.assertEqual(b.assess(dict(running, waiting=False)), "CHECK_PARENT")
        self.assertEqual(b.assess(dict(running, state="FAILED")), "CHECK_FAILURE")
        self.assertEqual(b.assess(dict(self.row, waiting=True)), "CHECK_PARENT")

    def test_output_projection(self):
        raw = dict(appId="app", items=[dict(self.row, rawError="internal")], truncated=False)
        self.assertNotIn("rawError", b.checked(raw, "app", b.filters("p"))["items"][0])
        with self.assertRaises(ValueError):
            b.checked(raw, "other", b.filters("p"))
        with self.assertRaises(ValueError):
            b.checked(raw, "app", b.filters(state="FAILED"))
        raw["items"].append(self.row)
        with self.assertRaises(ValueError):
            b.checked(raw, "app", b.filters("p"))

    def test_template_scope(self):
        with TemporaryDirectory() as dname:
            for template in ["annual-budget", "annual-budget-durable"]:
                folder = Path(dname) / template
                d.initialize(folder, "com.awspaas.user.apps.budgetdemo", "测试", template)
                self.assertEqual(
                    bool(list(folder.rglob("BudgetStatus.java"))), template.endswith("durable")
                )
