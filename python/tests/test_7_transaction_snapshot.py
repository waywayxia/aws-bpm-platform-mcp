import sys
from pathlib import Path
from types import SimpleNamespace
from unittest import IsolatedAsyncioTestCase
from unittest.mock import AsyncMock

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'examples'))
from verify_7_transaction_snapshot import ACTION, CMD, EXISTING, verify


class Check(IsolatedAsyncioTestCase):
    def setUp(self):
        self.old = [SimpleNamespace(action_code=k) for k in EXISTING]
        self.tool = SimpleNamespace(action_code=ACTION, version='1', read_only=True, destructive=False,
                                    tool_name='diagnostic_transaction_snapshot')
        self.client = AsyncMock()
        self.client.fetch_capabilities.return_value = SimpleNamespace(capabilities=self.old)
        self.client._request_cmd.return_value = dict(created=[ACTION], createdRelease=False, resealedChecksum='ok')
        self.client.execute.return_value = dict(transactions=[], jvmId='fixture', tracked=0, matched=0,
            capacity=256, truncated=False, skippedUpdates=0, source='LocalTxManager')

    async def test_default_read(self):
        self.assertEqual((await verify(self.client))['status'], 'TOOL_NOT_PUBLISHED')
        self.client._request_cmd.assert_not_called()

    async def test_publish(self):
        self.client.fetch_capabilities.side_effect = [SimpleNamespace(capabilities=x) for x in (self.old,self.old+[self.tool])]
        self.assertEqual((await verify(self.client,True))['status'], 'SNAPSHOT_READ')
        self.client._request_cmd.assert_awaited_once_with(CMD, {'confirm':'SEED_DIAGNOSTIC_TOOLS'})

    async def test_changed_catalog(self):
        self.client.fetch_capabilities.side_effect = [SimpleNamespace(capabilities=x) for x in (self.old,self.old[1:]+[self.tool])]
        self.assertEqual((await verify(self.client,True))['status'], 'REVIEW_RELEASE')
        self.client.execute.assert_not_called()

    async def test_existing(self):
        self.old.append(self.tool)
        self.assertEqual((await verify(self.client,True))['status'], 'SNAPSHOT_READ')
        self.client._request_cmd.assert_not_called()
        self.tool.destructive = True
        self.assertEqual((await verify(self.client))['status'], 'UNEXPECTED_TOOL')
