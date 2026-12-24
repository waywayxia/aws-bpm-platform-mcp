import hashlib
import json
from pathlib import Path
import sys
from tempfile import TemporaryDirectory
from unittest import IsolatedAsyncioTestCase
from unittest.mock import AsyncMock, patch
from zipfile import ZipFile

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "examples"))
import delivery_7 as d


class DeliveryTests(IsolatedAsyncioTestCase):
    def setUp(self):
        tmp = TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name).resolve()
        self.folder = self.root / "测试 工程"
        self.app = "com.awspaas.user.apps.checkdelivery"
        d.initialize(self.folder, self.app, "测试")
        self.project = d.Project(self.folder, (self.root, "123", 1))

    def test_structure(self):
        self.assertTrue((self.folder / "verify.py").is_file())
        root = self.folder / "src/main/java" / self.app.replace(".", "/")
        for package in ["event", "controller", "job", "atform", "service"]:
            self.assertTrue((root / package).is_dir())
        self.assertIn("package " + self.app + ".event;", (root / "event/SubmissionEvent.java").read_text())
        with self.assertRaises(FileExistsError):
            d.initialize(self.folder, self.app, "测试")

    def test_app_id(self):
        for invalid in [
            d.f.APP,
            "_platform.infra",
            "../project",
            "com.awspaas.user.apps.class",
            "com.awspaas.user.apps.bad-id",
        ]:
            with self.assertRaises(d.f.Stop):
                d.valid_app(invalid)

    def test_placeholders(self):
        process = self.project.spec["models"]["process"]["content"]
        with self.assertRaisesRegex(d.f.Stop, "UNRESOLVED"):
            d.expand(process, {})
        bound = d.expand(process, {"form.id": "form", "reviewer.uid": "business"})
        self.assertEqual(bound["formId"], "form")
        self.assertEqual(bound["tasks"][1]["route"]["users"], ["business"])
        self.assertEqual(
            d.listeners(bound), {("申报", "TASK_AFTER_COMPLETE", self.app + ".event.SubmissionEvent")}
        )

    def test_pending_marker(self):
        self.project.begin("app.upgrade")
        second = d.Project(self.folder, self.project.instance)
        with self.assertRaisesRegex(d.f.Stop, "READ_BACK"):
            second.begin("app.upgrade")
        self.assertEqual(second.state["pending"], "app.upgrade")

    def test_duplicate_group(self):
        for rows in [[], [{"name": "A", "id": "1"}, {"name": "A", "id": "2"}]]:
            with self.assertRaises(d.f.Stop):
                d.require_one(rows, "name", "A")

    async def test_groups_filter_and_paging(self):
        g = AsyncMock()
        g._request_cmd.side_effect = [
            {"teams": [dict(id="t", name="team", valid=True, members=["private"])]},
            dict(
                totalRecords=2,
                data=[dict(id="1", groupName="usable", isUse=True, isUnderReview=False, isDelete=True)],
            ),
            dict(totalRecords=2, data=[dict(id="2", groupName="other", isUse=False, isUnderReview=False)]),
        ]
        self.assertEqual(
            await d.groups(g, "用户"),
            dict(teams=[dict(id="t", name="team")], groups=[dict(id="1", name="usable")]),
        )

    async def test_reject_existing(self):
        call = AsyncMock(return_value={"installed": True})
        with self.assertRaisesRegex(d.f.Stop, "APP_ALREADY_EXISTS"):
            await self.project.create(call, None, None)
        self.assertEqual(call.await_count, 1)

    async def test_inventory_scope(self):
        call = AsyncMock(return_value={"models": [dict(appId="other", modelId="id")], "count": 1})
        with self.assertRaisesRegex(d.f.Stop, "INCOMPLETE_MODELS"):
            await d.inventory(call, self.app)

    async def test_cross_application_view(self):
        p = self.project
        p.state["created"] = True
        p.spec["models"] = {"ledger": dict(type="DW", content=dict(formId="other"))}
        with patch.object(p, "audit", AsyncMock()), patch.object(
            p, "bindings", return_value={}
        ), self.assertRaisesRegex(d.f.Stop, "CROSS_APP_SOURCE"):
            await p.models(AsyncMock())

    def test_unknown_asset_and_stale_config(self):
        p = self.project
        p.install.mkdir(parents=True)
        manifest = "<app><name>测试</name><version>1.0</version><buildNo>1</buildNo><installDate/></app>"
        (p.install / "manifest.xml").write_text(manifest)
        jar = p.folder / "build/libs" / (p.app + ".jar")
        jar.parent.mkdir(parents=True)
        with ZipFile(jar, "w") as z:
            z.writestr("delivery.properties", "process.id=current\n")
        p.state["jar"] = hashlib.sha256(jar.read_bytes()).hexdigest()
        with patch.object(p, "bindings", return_value={"process.id": "different"}), self.assertRaisesRegex(
            d.f.Stop, "STALE_BINDINGS"
        ):
            p.bundle(self.root / "out", 1)
        other = p.install / "local.properties"
        other.write_text("local")
        with patch.object(p, "bindings", return_value={"process.id": "current"}), self.assertRaisesRegex(
            d.f.Stop, "UNMANAGED_ASSET"
        ):
            p.bundle(self.root / "out", 1)
        self.assertFalse((self.root / "out").exists())

    async def test_read_only_no_existing_case(self):
        with self.assertRaisesRegex(d.f.Stop, "DEPLOY_AND_GRANT_FIRST"):
            await self.project.acceptance(False)

    def test_detail_template(self):
        target = self.root / "费用报销"
        d.initialize(target, self.app, "费用报销", "master-detail")
        spec = d.read(target / "delivery.json")
        self.assertEqual(list(spec["models"]), ["bo", "line", "form", "process", "ledger"])
        tasks = spec["models"]["process"]["content"]["tasks"]
        self.assertEqual(
            [task["executionListeners"][0]["event"] for task in tasks], ["TASK_BEFORE_COMPLETE"] * 2
        )
        self.assertTrue(tasks[1]["formPermissions"]["readonly"])
        self.assertEqual(len(list(target.rglob("ValidateLines.java"))), 1)
        self.assertFalse(list(self.folder.rglob("ValidateLines.java")))
        self.assertEqual(len(d.fixture_lines(spec["acceptance"])), 2)

    def test_detail_amounts(self):
        case = dict(
            amount="0.30", lines=[dict(ITEM_NAME="A", COST="0.10"), dict(ITEM_NAME="A", COST="0.20")]
        )
        self.assertEqual(len(d.fixture_lines(case)), 2)
        for cost in ["0.11", "-1", "0", "0.100", "1e-1", "NaN", None, 0.1]:
            case["lines"][0]["COST"] = cost
            with self.assertRaises(d.f.Stop):
                d.fixture_lines(case)
        for rows in [[], [dict(ITEM_NAME="A", COST="1")] * 21]:
            with self.assertRaises(d.f.Stop):
                d.fixture_lines(dict(amount=str(len(rows)), lines=rows))

    def test_names_bound_only_for_detail(self):
        p = self.project
        values = {"process.id": "proc", "bo.name": "BO_EU_A", "line.name": "BO_EU_B", "form.name": "表单"}
        with patch.object(p, "bindings", return_value=values):
            self.assertEqual(p.java_bindings(), {"process.id": "proc"})
            p.spec = d.example(self.app, "报销", "master-detail")
            self.assertEqual(set(p.java_bindings()), {"process.id", "bo.name", "line.name"})
            values["line.name"] = "BO_EU_B\nfoo=x"
            with self.assertRaisesRegex(d.f.Stop, "BAD_TABLE_BINDING"):
                p.java_bindings()

    async def test_no_touch_existing_rows(self):
        call = AsyncMock(
            return_value=dict(
                canAdd=True, canRemove=True, editable=dict(ITEM_NAME=True, COST=True), total=1, items=[{}]
            )
        )
        with self.assertRaisesRegex(d.f.Stop, "GRID_ROWS_MISMATCH"):
            await d.fill_grid(call, {}, [])
        call.assert_awaited_once_with("form.grid.list")

    async def test_grid_readonly_and_value(self):
        data = dict(
            canAdd=False,
            canRemove=False,
            editable=dict(ITEM_NAME=False, COST=False),
            total=1,
            items=[dict(editable=False, removable=False, values=dict(ITEM_NAME="A", COST="1.00"))],
        )
        call = AsyncMock(return_value=data)
        await d.grid_check(call, {}, [("A", 1)], True)
        with self.assertRaisesRegex(d.f.Stop, "GRID_VALUES_MISMATCH"):
            await d.grid_check(call, {}, [("A", 2)], True)
        data["editable"]["COST"] = True
        with self.assertRaisesRegex(d.f.Stop, "GRID_ACCESS_MISMATCH"):
            await d.grid_check(call, {}, [("A", 1)], True)

    def test_business_number_scoped_to_application(self):
        number = self.project.spec["acceptance"]["number"]
        self.assertNotEqual(number, d.example(self.app + "2", "测试")["acceptance"]["number"])
        self.assertEqual(number, d.example(self.app, "改名", "master-detail")["acceptance"]["number"])

    async def test_record_only_cannot_write(self):
        with self.assertRaisesRegex(d.f.Stop, "READ_ONLY_ACTION"):
            await self.project.acceptance(True, record_only=True)

    def test_drift_keeps_original_checksum(self):
        state = dict(
            baseline={"process": "old", "bo": "fixed"},
            processSections={"process": {"page": "a", "elements": "b"}},
        )
        actual = dict(process="new", bo="fixed")
        self.assertEqual(
            d.drift(state, actual, {"process": {"page": "a", "elements": "c"}}), {"process": ["elements"]}
        )
        self.assertEqual(d.drift(state, actual, state["processSections"]), {"process": ["checksum"]})
        self.assertEqual(state["baseline"]["process"], "old")

    def test_amount_tier_routes(self):
        spec = d.example(self.app, "采购", "amount-tiers")
        process = spec["models"]["process"]["content"]
        nodes = list(d.all_tasks(process))
        self.assertEqual(len(nodes), 7)
        self.assertEqual(len(d.listeners(process)), 8)
        self.assertTrue(all(t["formPermissions"]["readonly"] for t in nodes[1:]))
        cases = d.fixtures(spec["acceptance"], True, nodes)
        self.assertEqual([c["amount"] for c in cases], ["5000.00", "5000.01", "50000.00", "50000.01"])
        self.assertEqual([len(c["route"]) for c in cases], [2, 3, 3, 4])
        paths = nodes[0]["branch"]["paths"]
        self.assertEqual(
            [(p["condition"]["op"], p["condition"]["value"]) for p in paths[:2]],
            [("<=", "5000"), (">", "50000")],
        )
        self.assertTrue(paths[2]["default"])
        for c, index in zip(cases, [0, 2, 2, 1]):
            self.assertEqual(c["route"][1:], [t["title"] for t in paths[index]["tasks"]])
        cases[1]["number"] = cases[0]["number"]
        with self.assertRaisesRegex(d.f.Stop, "INVALID_FIXTURE"):
            d.fixtures(spec["acceptance"], True, nodes)

    def test_missing_tier_and_invalid_comment(self):
        spec = d.example(self.app, "采购", "amount-tiers")
        nodes = list(d.all_tasks(spec["models"]["process"]["content"]))
        plan = spec["acceptance"]
        plan["cases"].pop()
        with self.assertRaisesRegex(d.f.Stop, "UNCOVERED_NODE"):
            d.fixtures(plan, True, nodes)
        plan["cases"][0]["comments"].pop()
        with self.assertRaisesRegex(d.f.Stop, "INVALID_COMMENTS"):
            d.fixtures(plan, True, nodes)

    def test_batch_ledger(self):
        expected = {"A": d.Decimal("0.10"), "B": d.Decimal("0.20")}
        report = dict(
            items=[dict(DOC_NO="B", AMOUNT=0.20), dict(DOC_NO="A", AMOUNT=0.10)],
            total=2,
            totals={"AMOUNT": dict(sum=0.3, total="0.30")},
        )
        d.check_ledger(report, expected)
        report["totals"]["AMOUNT"]["total"] = "0.31"
        with self.assertRaisesRegex(d.f.Stop, "LEDGER_TOTAL_MISMATCH"):
            d.check_ledger(report, expected)
        report["items"][0]["DOC_NO"] = "A"
        with self.assertRaisesRegex(d.f.Stop, "LEDGER_MISMATCH"):
            d.check_ledger(report, expected)

    def test_custom_boundaries(self):
        spec = d.example(self.app, "采购", "amount-tiers", [1, 2])
        rows = spec["acceptance"]["cases"]
        self.assertEqual([r["amount"] for r in rows], ["1.00", "1.01", "2.00", "2.01"])
        for row in rows:
            self.assertEqual(len(d.fixture_lines(row)), 2)
        for pair in [(0, 1), (1, 1), (3, 2), (5, 10 ** 10)]:
            with self.assertRaisesRegex(d.f.Stop, "INVALID_LIMITS"):
                d.example(self.app, "采购", "amount-tiers", pair)
        with self.assertRaisesRegex(d.f.Stop, "LIMITS_REQUIRE_TIERS"):
            d.example(self.app, "采购", "simple", (1, 2))

    def test_actual_task_order(self):
        nodes = [dict(id="A", title="部门"), dict(id="B", title="财务")]
        ids = {"部门": "a", "财务": "b"}
        history = dict(
            myTaskHistoryTruncated=False,
            myTaskHistory=[
                dict(
                    controlState="complete",
                    endTime="done",
                    activityDefinitionId=n["id"],
                    taskInstanceId=ids[n["title"]],
                )
                for n in reversed(nodes)
            ],
        )
        d.check_history(history, nodes, ids)
        history["myTaskHistory"].reverse()
        with self.assertRaisesRegex(d.f.Stop, "ROUTE_HISTORY_MISMATCH"):
            d.check_history(history, nodes, ids)
        history["myTaskHistoryTruncated"] = True
        with self.assertRaisesRegex(d.f.Stop, "INCOMPLETE_HISTORY"):
            d.check_history(history, nodes, ids)

    def test_dynamic_purchase_bindings(self):
        target = self.root / "动态采购"
        d.initialize(target, self.app, "采购", "dynamic-purchase")
        spec = d.read(target / "delivery.json")
        self.assertTrue(list(target.rglob("RoutePurchase.java")))
        self.assertEqual(
            [v["starter"] for v in spec["acceptance"]["cases"]],
            ["reviewer", "submitter", "reviewer", "submitter"],
        )
        self.assertEqual(spec["models"]["form"]["content"]["fields"][-1]["addressPicker"], {"type": "user"})
        self.assertNotIn("addressPicker", spec["models"]["bo"]["content"]["fields"][-1])
        process = spec["models"]["process"]["content"]
        nodes = [
            dict(
                title=n["title"],
                route=dict(type=n["route"]["type"], formFormSet="MAIN.APPROVER", claimRoleId="role"),
            )
            for n in d.all_tasks(process)
        ]
        d.check_dynamic_routes(process, nodes, "MAIN", "role")
        with self.assertRaisesRegex(d.f.Stop, "WRONG_PERSON_FIELD"):
            d.check_dynamic_routes(process, nodes, "OTHER", "role")
        with self.assertRaisesRegex(d.f.Stop, "WRONG_CLAIM_ROLE"):
            d.check_dynamic_routes(process, nodes, "MAIN", "other")
        nodes[-1]["route"]["type"] = "fixedUsers"
        with self.assertRaisesRegex(d.f.Stop, "ROUTE_TYPE_MISMATCH"):
            d.check_dynamic_routes(process, nodes, "MAIN", "role")

    async def test_shared_claim_requires_matching_inboxes(self):
        self.project.state["claimRole"] = "r"
        task = dict(
            activityDefinitionId="n", taskInstanceId="t", claimType=2, claimResourceId="r", claimable=True
        )
        row = dict(total=1, items=[task])
        st = dict(tasks=[task], activeTaskCount=1)
        sub = AsyncMock(return_value=row)
        rev = AsyncMock(return_value=dict(total=1, items=[dict(task, taskInstanceId="other")]))
        with self.assertRaisesRegex(d.f.Stop, "CLAIM_MISMATCH"):
            await d.shared_claim(self.project, sub, rev, "i", dict(id="n"), st)
        self.assertNotIn("pending", self.project.state)
        self.assertEqual(rev.await_count, 1)

    async def test_shared_claim_readback(self):
        self.project.state["claimRole"] = "r"
        task = dict(
            activityDefinitionId="n", taskInstanceId="t", claimType=2, claimResourceId="r", claimable=True
        )
        row = dict(total=1, items=[task])
        st = dict(tasks=[task], activeTaskCount=1)
        sub = AsyncMock(side_effect=[row, dict(total=0)])
        rev = AsyncMock(
            side_effect=[
                row,
                dict(verified=True, operation="claim", taskInstanceId="t", processInstanceId="i"),
            ]
        )
        await d.shared_claim(self.project, sub, rev, "i", dict(id="n"), st)
        self.assertNotIn("pending", self.project.state)
        rev.assert_awaited_with("task.claim", operation="claim", taskInstanceId="t")

    def test_leader_template(self):
        target = self.root / "主管"
        d.initialize(target, self.app, "采购", "department-leader")
        spec = d.read(target / "delivery.json")
        self.assertTrue(list(target.rglob("CheckLeaders.java")))
        self.assertEqual(spec["models"]["leader"]["content"]["tasks"][1]["route"], dict(type="deptLeader"))
        self.assertEqual(spec["acceptance"]["process"], "process")
        self.assertNotIn("orgParts", spec)

    async def test_hierarchy_only_for_created_lab(self):
        call = AsyncMock()
        with self.assertRaisesRegex(d.f.Stop, "EXPECTED_LEADER_PROJECT"):
            await self.project.hierarchy(call)
        self.project.spec["leaderLab"] = True
        self.project.state.update(created=True, orgSeed="old")
        with self.assertRaisesRegex(d.f.Stop, "CHECK_PARTIAL_ORG"):
            await self.project.hierarchy(call)
        call.assert_not_awaited()

    async def test_organization_scope(self):
        p = self.project
        p.spec["leaderLab"] = True
        p.state["created"] = True

        async def org(action, **a):
            if action == "org.bootstrap":
                user = a["users"][0]["uid"] if a["users"] else None
                key = next((k for k, v in p.state["orgParts"].items() if v == user), None)
                dept = {None: "root", "head": "root", "regional": "middle", "buyer": "leaf"}[key]
                return dict(
                    companyId="company", deptId=dept, roleId="role", managers=[user] if user else []
                )
            if action == "org.department.create":
                dept = next(k for k in ["middle", "leaf", "empty"] if k not in p.state["orgParts"])
                return dict(**a, created=True, deptId=dept)
            return dict(**a, created=True)

        call = AsyncMock(side_effect=org)
        self.assertEqual((await p.hierarchy(call))["managers"], 3)
        self.assertEqual((await p.hierarchy(call))["status"], "ALREADY_RECORDED")
        self.assertEqual(call.await_count, 12)
        self.assertEqual(len(p.state["orgParts"]), 11)

    async def test_never_promote_reused_user(self):
        p = self.project
        p.spec["leaderLab"] = True
        p.state["created"] = True

        async def org(action, **a):
            if action == "org.bootstrap":
                self.assertEqual(a["users"], [])
                return dict(companyId="company", deptId="root", roleId="role", managers=[])
            if action == "org.department.create":
                return dict(**a, created=True, deptId=a["deptName"])
            return dict(**a, created=False)

        with self.assertRaisesRegex(d.f.Stop, "ORG_USER_MISMATCH"):
            await p.hierarchy(org)
        self.assertEqual(p.state["pending"], "org.user.create:head")

    def test_leader_policies_are_separate_from_fixture(self):
        for policy in ["local", "parent", "nearest"]:
            target = self.root / policy
            d.initialize(target, self.app, "审批", "department-leader", leader_policy=policy)
            spec = d.read(target / "delivery.json")
            self.assertNotIn("leaderLab", spec)
            self.assertNotIn("leader", spec["models"])
            self.assertEqual(
                spec["models"]["process"]["content"]["tasks"][1]["route"],
                {"type": "formUser", "field": "APPROVER"},
            )
            self.assertTrue(list(target.rglob("AssignLeader.java")))
            self.assertFalse(list(target.rglob("CheckLeaders.java")))
        with self.assertRaisesRegex(d.f.Stop, "INVALID_LEADER_POLICY"):
            d.example(self.app, "审批", "simple", leader_policy="nearest")
