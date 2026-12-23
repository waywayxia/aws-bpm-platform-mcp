import copy
import tempfile
import unittest
from pathlib import Path

from aws_dynamic_mcp.change_set import ChangeSet, ChangeSetError, digest


class MemoryAdapter:
    def __init__(self):
        self.models = {("DW", "view"): {"content": {"sort": {"field": "AMOUNT", "direction": "desc"}, "rangeField": "AMOUNT"}}}
        self.fail_after_write = False

    def read(self, model_type, model_id):
        value = copy.deepcopy(self.models[(model_type, model_id)])
        value["checksum"] = digest(value["content"])
        return value

    def apply(self, model_type, model_id, patch):
        self.models[(model_type, model_id)]["content"].update(copy.deepcopy(patch))
        if self.fail_after_write:
            self.fail_after_write = False
            raise TimeoutError("simulated lost response after commit")
        return {"status": "APPLIED", "saved": True, "published": False}


def manifest():
    original = {"sort": {"field": "AMOUNT", "direction": "desc"}, "rangeField": "AMOUNT"}
    ascending = {"sort": {"field": "AMOUNT", "direction": "asc"}, "rangeField": "AMOUNT"}
    return {"id": "unit", "appId": "demo", "steps": [
        {"id": "sort-up", "modelType": "DW", "modelId": "view", "expectedBefore": original,
         "patch": {"sort": {"field": "AMOUNT", "direction": "asc"}},
         "expectedAfter": ascending, "rollbackPatch": {"sort": {"field": "AMOUNT", "direction": "desc"}}},
        {"id": "clear-range", "modelType": "DW", "modelId": "view", "dependsOn": ["sort-up"], "expectedBefore": ascending,
         "patch": {"rangeField": ""}, "expectedAfter": {"sort": {"field": "AMOUNT", "direction": "asc"}, "rangeField": ""},
         "rollbackPatch": {"rangeField": "AMOUNT"}},
    ]}


class ChangeSetTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.adapter = MemoryAdapter()
        self.runner = ChangeSet(manifest(), self.temp.name, self.adapter)

    def tearDown(self):
        self.temp.cleanup()

    def test_interruption_resume_selective_compensation(self):
        with self.assertRaisesRegex(ChangeSetError, "intentional interruption"):
            self.runner.apply(stop_after="sort-up")
        state = ChangeSet(manifest(), self.temp.name, self.adapter).apply()
        self.assertEqual("APPLIED", state["status"])
        with self.assertRaisesRegex(ChangeSetError, "dependent steps remain applied"):
            ChangeSet(manifest(), self.temp.name, self.adapter).rollback(["sort-up"])
        rolled = ChangeSet(manifest(), self.temp.name, self.adapter).rollback(["clear-range"])
        self.assertEqual("PARTIAL", rolled["status"])
        self.assertEqual("asc", self.adapter.read("DW", "view")["content"]["sort"]["direction"])
        self.assertEqual("AMOUNT", self.adapter.read("DW", "view")["content"]["rangeField"])
        final = self.runner.rollback(["sort-up"])
        self.assertEqual("ROLLED_BACK", final["status"])
        self.assertEqual(manifest()["steps"][0]["expectedBefore"], self.adapter.read("DW", "view")["content"])

    def test_lost_apply_response_is_resolved_by_readback(self):
        self.adapter.fail_after_write = True
        with self.assertRaises(TimeoutError):
            self.runner.apply()
        state = ChangeSet(manifest(), self.temp.name, self.adapter).apply()
        self.assertEqual("APPLIED", state["status"])
        self.assertEqual(1, state["steps"]["sort-up"]["attempts"])

    def test_drift_blocks_write(self):
        self.adapter.models[("DW", "view")]["content"]["rangeField"] = "OTHER"
        with self.assertRaisesRegex(ChangeSetError, "expectedBefore"):
            self.runner.apply()



    def test_lost_rollback_response_is_resolved_by_readback(self):
        self.runner.apply()
        self.adapter.fail_after_write = True
        with self.assertRaises(TimeoutError):
            self.runner.rollback(["clear-range"])
        self.assertEqual("ROLLING_BACK",self.runner.status()["status"])
        state = ChangeSet(manifest(), self.temp.name, self.adapter).rollback(["clear-range"])
        self.assertEqual("PARTIAL", state["status"])
        self.assertEqual("ROLLED_BACK", state["steps"]["clear-range"]["status"])

    def test_cross_model_steps_follow_dependencies_and_compensate(self):
        class MultiAdapter(MemoryAdapter):
            def __init__(self):
                super().__init__()
                self.models[("BO", "main")] = {"content": {"fields": [{"name": "A"}]}}
        adapter = MultiAdapter()
        before = {"fields": [{"name": "A"}]}
        after = {"fields": [{"name": "A"}, {"name": "B"}]}
        spec = {"id": "cross-model", "appId": "demo", "steps": [
            {"id": "bo", "modelType": "BO", "modelId": "main", "expectedBefore": before,
             "patch": {"fields": after["fields"]}, "expectedAfter": after,
             "rollbackPatch": {"fields": before["fields"]}},
            {"id": "dw", "modelType": "DW", "modelId": "view", "dependsOn": ["bo"],
             "expectedBefore": manifest()["steps"][0]["expectedBefore"],
             "patch": {"sort": {"field": "AMOUNT", "direction": "asc"}},
             "expectedAfter": manifest()["steps"][0]["expectedAfter"],
             "rollbackPatch": {"sort": {"field": "AMOUNT", "direction": "desc"}}},
        ]}
        runner = ChangeSet(spec, self.temp.name, adapter)
        self.assertEqual("APPLIED", runner.apply()["status"])
        self.assertEqual("ROLLED_BACK", runner.rollback(["bo", "dw"])["status"])
        self.assertEqual(before, adapter.read("BO", "main")["content"])

    def test_changed_manifest_blocks_resume(self):
        with self.assertRaisesRegex(ChangeSetError, "intentional interruption"):
            self.runner.apply(stop_after="sort-up")
        altered = manifest()
        altered["steps"][1]["patch"]["rangeField"] = "AMOUNT"
        with self.assertRaisesRegex(ChangeSetError, "manifest changed"):
            ChangeSet(altered, self.temp.name, self.adapter).apply()


    def test_resume_after_second_write_lost(self):
        with self.assertRaisesRegex(ChangeSetError,'intentional interruption'):
            self.runner.apply(stop_after='sort-up')
        self.adapter.fail_after_write=True
        with self.assertRaises(TimeoutError):
            self.runner.apply()
        for _ in range(2):
            state=ChangeSet(manifest(),self.temp.name,self.adapter).apply()
            self.assertEqual([1,1],[v['attempts'] for v in state['steps'].values()])

    def test_resume_when_final_step_restores_initial_value(self):
        spec=manifest();step=spec['steps'][1]
        step.update(patch={'sort':{'field':'AMOUNT','direction':'desc'}},
                    expectedAfter=spec['steps'][0]['expectedBefore'],rollbackPatch=spec['steps'][0]['patch'])
        runner=ChangeSet(spec,self.temp.name,self.adapter)
        runner.apply()
        self.assertEqual([1,1],[v['attempts'] for v in runner.apply()['steps'].values()])

    def test_no_replay_on_manual_revert(self):
        with self.assertRaisesRegex(ChangeSetError,'intentional interruption'):
            self.runner.apply(stop_after='sort-up')
        self.adapter.apply('DW','view',manifest()['steps'][0]['rollbackPatch'])
        with self.assertRaises(ChangeSetError):self.runner.apply()
        self.assertEqual(1,self.runner.status()['steps']['sort-up']['attempts'])

    def test_transitive_rollback_block(self):
        spec=manifest();prior=spec['steps'][1]['expectedAfter']
        spec['steps'].append(dict(id='third',modelType='DW',modelId='view',dependsOn=['clear-range'],
            expectedBefore=prior,expectedAfter=dict(prior,pageSize=3),patch={'pageSize':3},rollbackPatch={'pageSize':2}))
        runner=ChangeSet(spec,self.temp.name,self.adapter);runner.apply()
        with self.assertRaisesRegex(ChangeSetError,'dependent steps'):runner.rollback(['sort-up','clear-range'])

    def test_guard_rechecked_on_rollback(self):
        self.adapter.models[('BO','main')]={'content':{'label':'old'}}
        spec=manifest();spec['preconditions']=[dict(modelType='BO',modelId='main',checksum=self.adapter.read('BO','main')['checksum'])]
        runner=ChangeSet(spec,self.temp.name,self.adapter);runner.apply()
        self.adapter.apply('BO','main',{'label':'new'})
        with self.assertRaisesRegex(ChangeSetError,'precondition drift'):runner.rollback(['clear-range'])

    def test_unrelated_drift_stops_rollback(self):
        self.runner.apply();self.adapter.apply('DW','view',{'pageSize':77})
        with self.assertRaises(ChangeSetError):self.runner.rollback(['clear-range'])

    def test_unresolved_step_blocks_parent_rollback(self):
        with self.assertRaisesRegex(ChangeSetError,'intentional interruption'):
            self.runner.apply(stop_after='sort-up')
        self.adapter.fail_after_write=True
        with self.assertRaises(TimeoutError):self.runner.apply()
        with self.assertRaisesRegex(ChangeSetError,'dependent steps'):self.runner.rollback(['sort-up'])


if __name__ == "__main__":
    unittest.main()
