from pathlib import Path
import sys
from tempfile import TemporaryDirectory
from unittest import TestCase
from decimal import Decimal

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "examples"))
import delivery_7 as d
import budget_7 as b


class BudgetTests(TestCase):
    def setUp(self):
        self.app = "com.awspaas.user.apps.budgetdemo"
        self.spec = d.example(self.app, "预算", "annual-budget")
        self.case = self.spec["acceptance"]

    def test_template(self):
        models = self.spec["models"]
        self.assertEqual(len(models), 9)
        parent = models["process"]["content"]
        child = models["child"]["content"]
        self.assertIn("signalWait", parent["tasks"][1])
        self.assertNotIn("executionListeners", parent["tasks"][-1])
        self.assertEqual(child["executionListeners"][0]["event"], "PROCESS_AFTER_COMPLETE")
        self.assertEqual(child["tasks"][1]["returnAction"]["name"], "退回重编")
        self.assertEqual(child["tasks"][1]["route"]["type"], "formUser")
        with TemporaryDirectory() as root:
            folder = Path(root) / "工程"
            d.initialize(folder, self.app, "预算", "annual-budget")
            self.assertEqual(
                {p.stem for p in folder.rglob("*.java")},
                {"BudgetRollup", "Dispatch", "ChildEnded", "ValidateBudget"},
            )

    def test_scope(self):
        self.assertEqual(b.manifest(self.case), "RD:研发部:A,MKT:市场部:B,OPS:运营部:A")
        self.case["scopes"] = self.case["scopes"][:1]
        self.assertEqual(b.manifest(self.case), "RD:研发部:A")
        self.case["scopes"] *= 2
        with self.assertRaisesRegex(d.f.Stop, "BAD_SCOPE"):
            b.manifest(self.case)

    def test_invalid_inputs(self):
        for patch in [
            dict(code="a:b"),
            dict(owner="admin"),
            dict(amount="1.001"),
            dict(name="部门,A"),
            dict(amount="0.00"),
            dict(draft="150000.25"),
        ]:
            case = dict(self.case, scopes=[dict(self.case["scopes"][0], **patch)])
            with self.assertRaises(d.f.Stop):
                b.manifest(case)

    def test_no_draft_in_ledger(self):
        data = dict(
            total=1,
            items=[dict(AMOUNT="80000.15")],
            totals=dict(AMOUNT=dict(sum="80000.15", total="80000.15")),
        )
        b.check_ledger(data, [Decimal("80000.15")])
        with self.assertRaisesRegex(d.f.Stop, "BUDGET_LEDGER_TOTAL"):
            b.check_ledger(data, [Decimal("85000.15")])

    def test_return_action(self):
        record = ("id", "user", "部门复核", "退回重编", "修改")
        comment = dict(
            zip(("taskInstanceId", "createUser", "activityName", "actionName", "message"), record)
        )
        st = dict(comments=[comment], commentsTruncated=False, commentCount=1)
        b.check_comments(st, [record])
        comment["actionName"] = "提交"
        with self.assertRaisesRegex(d.f.Stop, "BUDGET_COMMENTS"):
            b.check_comments(st, [record])

    def test_only_final_amount_restores_flow(self):
        self.assertEqual(
            b.expected_progress(self.case["scopes"]),
            [
                [0, "0.00", False],
                [1, "150000.25", False],
                [1, "150000.25", False],
                [2, "230000.40", False],
                [3, "280000.00", True],
            ],
        )
        self.assertEqual(
            b.expected_progress([self.case["scopes"][1]]),
            [[0, "0.00", False], [0, "0.00", False], [1, "80000.15", True]],
        )

    def test_durable_template_adds_reconcile_bo(self):
        spec = d.example(self.app, "预算", "annual-budget-durable")
        self.assertTrue(spec["budgetDurable"])
        self.assertIn("reconcile", spec["models"])
        self.assertEqual(
            [f["name"] for f in spec["models"]["reconcile"]["content"]["fields"]],
            ["PARENT_ID", "IDEMPOTENCY_KEY", "STATE", "ATTEMPTS", "LAST_ERROR", "UPDATED_AT"],
        )
        self.assertEqual(
            set(spec["models"]) - {"reconcile"}, set(d.example(self.app, "预算", "annual-budget")["models"])
        )


class PlanTemplateTests(TestCase):
    def setUp(self):
        self.plan = d.read(Path(__file__).resolve().parents[2] / "docs/purchase-plan.json")
        self.app = "com.awspaas.user.apps.planfixture"

    def build(self):
        return d.example(self.app, "采购需求", "plan-rollup", plan=self.plan)

    def test_purchase(self):
        spec = self.build()
        self.assertTrue(spec["budgetDurable"])
        rows = spec["acceptance"]["scopes"]
        self.assertEqual(
            b.expected_progress(rows),
            [[0, "0.00", False], [1, "13000.00", False], [1, "13000.00", False], [2, "16500.75", True]],
        )
        self.assertEqual(b.line_values(rows[1], "draft"), {"备件": Decimal("4000.75")})
        self.assertEqual(len(b.line_values(rows[0], "amount")), 3)
        models = spec["models"]
        self.assertEqual(models["childForm"]["content"]["grids"][0]["fields"][-1]["title"], "采购金额")
        self.assertIn("signalWait", models["process"]["content"]["tasks"][1])
        self.assertEqual(models["process"]["content"]["tasks"][2]["title"], "采购汇审")

    def test_minimal(self):
        self.plan = dict(
            number="H-1",
            year="2027",
            scopes=[dict(code="A", name="项目组", owner="submitter", lines=[dict(item="设计", value="0.50")])],
        )
        self.assertEqual(self.build()["acceptance"]["scopes"][0]["amount"], "0.50")

    def test_invalid_plan(self):
        original = self.plan
        for patch in [
            dict(extra=1),
            dict(scopes=[]),
            dict(reviewTitle="子单编制"),
            dict(metric="<>"),
            dict(actors=dict(submitter="admin", reviewer="reviewer")),
        ]:
            self.plan = dict(original, **patch)
            with self.assertRaises(d.f.Stop):
                self.build()

    def test_invalid_lines(self):
        for lines in [
            [],
            [dict(item="x", value="1.111")],
            [dict(item="x", value="1.00")] * 2,
            [dict(item="x", value="0.00")],
        ]:
            self.plan["scopes"][0]["lines"] = lines
            with self.assertRaises(d.f.Stop):
                self.build()

    def test_roster(self):
        import roster_7 as r

        with TemporaryDirectory() as root:
            folder = Path(root) / "app"
            d.initialize(folder, self.app, "派单", "plan-roster", plan=self.plan)
            spec = d.read(folder / "delivery.json")
            models = spec["models"]
            self.assertEqual(len(models), 11)
            self.assertNotIn("SCOPES", models["ledger"]["content"]["columns"])
            self.assertNotEqual(
                spec["acceptance"]["number"],
                d.example(self.app + "x", "派单", "plan-roster", plan=self.plan)["acceptance"]["number"],
            )
            rows = r.records(spec["acceptance"]["scopes"], {"submitter": "u", "reviewer": "v"})
            self.assertTrue(r.matches("LAB:实验中心:u:v:d,OPS:保障中心:v:u:e", rows))
            self.assertFalse(r.matches("LAB:实验中心:u:v:d,OPS:保障中心:u:v:e", rows))
            self.assertIn("BudgetRollup.frozen(id)", next(folder.rglob("BudgetRepair.java")).read_text())
            self.assertIn("PlanRoster.read", next(folder.rglob("BudgetRollup.java")).read_text())

    def test_picker_script(self):
        import shutil, subprocess

        if not shutil.which("node"):
            self.skipTest("requires Node")
        form = d.example(self.app, "派单", "plan-roster", plan=self.plan)["models"]["form"]["content"]
        code = d.expand(form["scripts"][0]["code"], {"roster.name": "BO_EU_TEST"})
        subprocess.run(
            [
                "node",
                "-e",
                """const assert=require('assert');
const fields={PICK_OWNER:'u',PICK_CHECK:'v',PICK_CODE:'LAB',PICK_DEPT:'dept'};
const result={}; let warnings=0;
const ctx={ui:key=>({getVal:()=>fields[key],setVal:v=>fields[key]=v}),feedback:{warning:()=>warnings++},grid:name=>({getData:()=>[{ID:'x',SCOPE_KEY:'LAB'}],row:id=>({setValue:(v,k)=>{assert.equal(id,'x');result[k]=v}})})};
function fill(){"""
                + code
                + """}
fill.call(ctx);assert.deepEqual(result,{RESP_DEPT:'dept',OWNER_UID:'u',CHECK_UID:'v'});assert.equal(fields.PICK_CODE,'');
fields.PICK_CODE='LAB';fields.PICK_CHECK='u';fill.call(ctx);assert.equal(warnings,1);assert.equal(result.CHECK_UID,'v');""",
            ],
            check=True,
        )
