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
