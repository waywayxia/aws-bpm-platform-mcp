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
