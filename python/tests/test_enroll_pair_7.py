from pathlib import Path
import sys
from unittest import IsolatedAsyncioTestCase
from unittest.mock import patch,AsyncMock,Mock
sys.path.insert(0,str(Path(__file__).resolve().parents[1]/'examples'))
import enroll_pair_7 as pair


class PairTests(IsolatedAsyncioTestCase):
    def setUp(self):
        self.inst=(Path('/fixture'),'pid',1)
        for c in [patch.object(pair.channel,'guard'),patch('builtins.print')]:
            c.start();self.addCleanup(c.stop)

    async def test_correct_entry_is_untouched(self):
        with patch.object(pair,'registered',return_value=True),patch.object(pair,'verify_actor',AsyncMock(return_value=True)),patch.object(pair.channel,'_backend') as store:
            await pair.register(self.inst,'submitter','user')
            store.assert_not_called()

    async def test_no_implicit_overwrite(self):
        with patch.object(pair,'registered',return_value=True),patch.object(pair,'verify_actor',AsyncMock(return_value=False)),patch.object(pair.f,'prompt',return_value='0'),patch.object(pair.channel,'_backend') as store:
            for role in ('submitter','reviewer'):
                with self.assertRaises(pair.f.Stop):await pair.register(self.inst,role,'user')
            store.assert_not_called()

    async def test_save_only_after_verified_login(self):
        client=AsyncMock();client.actor='user';client.execute.return_value={'total':0}
        client.fetch_capabilities.return_value=Mock()
        client.fetch_capabilities.return_value.by_tool_name.return_value=Mock(action_code='task.list.mine',read_only=True,version='1')
        with patch.object(pair,'registered',return_value=False),patch.object(pair,'Session') as factory,patch.object(pair,'verify_actor',AsyncMock(return_value=True)),patch.object(pair.f,'prompt',return_value='SAVE'),patch.object(pair.getpass,'getpass',return_value='fixture'),patch.object(pair.channel,'_backend') as store:
            factory.return_value.__aenter__.return_value=client
            await pair.register(self.inst,'reviewer','user')
            self.assertEqual(store.return_value.set_password.call_count,1)
            self.assertEqual(store.return_value.set_password.call_args.args[0],pair.channel.service(self.inst,'reviewer'))
