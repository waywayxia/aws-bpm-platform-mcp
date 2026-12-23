import io
import sys
from pathlib import Path
from unittest import IsolatedAsyncioTestCase
from unittest.mock import AsyncMock, patch
from zipfile import ZipFile
import httpx

sys.path.insert(0, str(Path(__file__).resolve().parents[1]/'examples'))
import upgrade_7 as u


class UpgradeTests(IsolatedAsyncioTestCase):
    def test_manifest(self):
        for field in ('', '<installDate/>'):
            buf = io.BytesIO()
            with ZipFile(buf,'w') as z:
                z.writestr('manifest.xml', '<app><version>1.0</version><buildNo>4</buildNo>'+field+'</app>')
            if field:
                u.validate_upgrade(buf.getvalue())
            else:
                with self.assertRaises(u.Stop):
                    u.validate_upgrade(buf.getvalue())

    def test_only_six_expected(self):
        plan = dict(activeCount=44,added=list(u.ADDED),changed={},onlyPublished=[],disabled=[],previewId='x')
        u.checked_plan(plan,44,u.ADDED)
        for change in [dict(added=['other']),dict(changed={'x':['schema']}),dict(disabled=['custom']),
                       dict(onlyPublished=['custom']),dict(activeCount=43),dict(previewId='')]:
            with self.assertRaises(u.Stop):
                u.checked_plan(dict(plan,**change),44,u.ADDED)

    def test_verify_existing_definitions(self):
        old = dict(actionCode='fixture',readOnly=True)
        data = dict(version='v',capabilities=[old])
        more = [dict(actionCode=c) for c in u.ADDED]
        u.preserved(data,dict(version='v',capabilities=more+[old]))
        for items in [more,more+[dict(old,readOnly=False)],more+[old,old]]:
            with self.assertRaises(u.Stop):
                u.preserved(data,dict(version='v',capabilities=items))

    async def test_upload_timeout_no_replay(self):
        client = AsyncMock()
        client.post.side_effect = httpx.ReadTimeout('timeout')
        task = u.Upgrade((Path('/nonexistent'), '0', 1), client)
        with patch.object(task,'guard'), patch.object(task,'pending_upgrade',AsyncMock(return_value=[])):
            with self.assertRaises(httpx.ReadTimeout):
                await task.deploy(b'fixture')
        client.post.assert_awaited_once()

    async def test_no_other_action(self):
        task = u.Upgrade((Path('/nonexistent'), '0', 1), AsyncMock())
        with self.assertRaises(u.Stop):
            await task._request_cmd(u.DEFINITIONS_CMD,dict(action='sync_apply',actionCodes='app.get'))
        task.client.post.assert_not_called()
