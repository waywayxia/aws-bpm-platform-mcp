from unittest import IsolatedAsyncioTestCase
from unittest.mock import AsyncMock
from pathlib import Path
import sys
sys.path.insert(0, str(Path(__file__).resolve().parents[1]/'examples'))
from sync_7_tools import sync, AwsGatewayError


class SyncTests(IsolatedAsyncioTestCase):
    def setUp(self):
        self.client=AsyncMock()
        self.plan=dict(added=['a'],changed={'b':['description']},onlyPublished=['custom'],disabled=['off'],
                       previewId='one',releaseVersion='V1',activeCount=2)
        self.result=dict(created=['a'],updated=[],skipped=[],createdRelease=False,resealedChecksum='ok')
        self.client._request_cmd.return_value=self.plan

    async def test_preview_only(self):
        self.assertEqual((await sync(self.client))['status'],'PREVIEW')
        self.assertEqual(self.client._request_cmd.await_count,1)

    async def test_reject(self):
        for codes in [['a','a'],['off'],['custom'],['a','missing']]:
            self.assertEqual((await sync(self.client,codes,'one'))['status'],'INVALID_SELECTION')
        self.assertEqual((await sync(self.client,['a'],'stale'))['status'],'SYNC_STALE')
        self.assertEqual(self.client._request_cmd.await_count,5)

    async def test_selected(self):
        self.client._request_cmd.side_effect=[self.plan,self.result,dict(self.plan,added=[],activeCount=3)]
        self.assertEqual((await sync(self.client,['a'],'one'))['status'],'VERIFIED')
        self.assertEqual(self.client._request_cmd.await_args_list[1].args[1]['actionCodes'],'a')

    async def test_drift(self):
        self.client._request_cmd.side_effect=[self.plan,self.result,dict(self.plan,added=[],activeCount=3,disabled=[])]
        self.assertEqual((await sync(self.client,['a'],'one'))['status'],'REVIEW_RELEASE')

    async def test_no_retry(self):
        self.client._request_cmd.side_effect=[self.plan,AwsGatewayError('timeout')]
        self.assertEqual((await sync(self.client,['a'],'one'))['status'],'APPLY_UNCONFIRMED')
        self.assertEqual(self.client._request_cmd.await_count,2)
