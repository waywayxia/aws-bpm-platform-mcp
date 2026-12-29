import sys
import tempfile
from pathlib import Path
from unittest import IsolatedAsyncioTestCase
from unittest.mock import patch

sys.path.insert(0,str(Path(__file__).resolve().parents[1]/'examples'))
import doctor_7 as d


class ReadinessTests(IsolatedAsyncioTestCase):
    def test_unpublished(self):
        self.assertEqual(d.classify('4',None,None),'CHECK_RELEASE_HISTORY')

    def test_partial_upgrade(self):
        catalog = {'capabilities':[{'actionCode':str(i)} for i in range(44)]}
        plan = dict(previewId='fixture',activeCount=44,added=list(d.ADDED),changed={},onlyPublished=[],disabled=[])
        self.assertEqual(d.classify('4',catalog,plan),'CHECK_UPGRADE_SNAPSHOT')
        plan['disabled']=['custom']
        with self.assertRaises(d.f.Stop):
            d.classify('4',catalog,plan)

    def test_compatible_builds(self):
        with patch.object(d.f,'verify_catalog') as verify:
            for build,n,expected in [('3',44,'UPGRADE_AVAILABLE'),('4',50,'UPGRADE_AVAILABLE'),('5',50,'VERIFY_STDIO')]:
                data = {'capabilities':[{'actionCode':str(i)} for i in range(n)]}
                plan = dict(previewId='fixture',activeCount=n,added=[],changed={},onlyPublished=[],disabled=[])
                self.assertEqual(d.classify(build,data,plan),expected)
            self.assertEqual(verify.call_count,3)

    async def test_no_auth_on_missing_app_or_pending_media(self):
        with tempfile.TemporaryDirectory() as tmp:
            home=Path(tmp)
            file=home/'fixture.app'
            file.write_bytes(b'fixture')
            pkgs={'4':(file,d.hashlib.sha256(b'fixture').hexdigest(),'contract',50)}
            with patch.object(d.f,'target',return_value=(home,'123',42)),patch.object(d.f,'PACKAGES',pkgs), \
                 patch.object(d.f,'select_build'),patch.object(d,'validate_upgrade'),patch.object(d.f,'item_for') as item:
                self.assertEqual(await d.inspect({},True),'INSTALL_AVAILABLE')
                (home/'apps/upload').mkdir(parents=True)
                (home/'apps/upload'/d.f.FILE).touch()
                self.assertEqual(await d.inspect({},True),'CHECK_STAGED_MEDIA')
                item.return_value.sign_in.assert_not_called()
