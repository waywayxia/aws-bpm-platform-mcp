from pathlib import Path
import sys
from unittest import TestCase
from decimal import Decimal

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "examples"))
import delivery_7 as d
import contract_7 as c


class ContractTests(TestCase):
    def test_graph(self):
        spec = d.example("com.awspaas.user.apps.test", "合同", "contract-review")
        models = spec["models"]
        inputs = models["form"]["content"]["fields"]
        self.assertEqual(
            [f["name"] for f in inputs], [f["name"] for f in models["bo"]["content"]["fields"]]
        )
        self.assertFalse(inputs[-1]["isDisplay"])
        start, vote, count = models["process"]["content"]["tasks"]
        self.assertEqual(start["branch"]["type"], "parallel")
        self.assertEqual(
            [t["title"] for t in d.all_tasks({"tasks": [start]}) if t is not start],
            [t[0] for t in c.BRANCHES],
        )
        self.assertTrue(vote["collaboration"]["manageParticipants"])
        self.assertEqual([v["actionName"] for v in vote["commentModels"]], ["同意", "不同意"])
        self.assertEqual(count["branch"]["paths"][0]["tasks"][0]["completionCondition"], 0.5)
        self.assertTrue(count["branch"]["paths"][1]["default"])

    def test_schedule(self):
        for revise in (True, False):
            steps = c.steps(revise)
            self.assertEqual([len(s[0]) for s in steps], [1, 3, 2, 1, 2, 1, 1, 1 if revise else 2])
            self.assertEqual(steps[4][1], "不同意" if revise else "同意")
            self.assertEqual(steps[-1][0][0][0], "修订登记" if revise else c.ARCHIVE)

    def test_parallel_tasks_keyed_by_node_and_person(self):
        users = {c.A: "a", c.B: "b"}
        nodes = {n: {"id": n} for n, _ in c.BRANCHES}
        rows = [
            dict(activityDefinitionId=n, target=users[a], taskInstanceId=str(i))
            for i, (n, a) in enumerate(c.BRANCHES)
        ]
        self.assertEqual(len(c.task_map(rows[::-1], c.BRANCHES, nodes, users)), 3)
        for broken in [rows[:2], rows + rows[:1], [rows[0], rows[1], dict(rows[2], taskInstanceId="0")]]:
            with self.assertRaises(d.f.Stop):
                c.task_map(broken, c.BRANCHES, nodes, users)

    def test_votes_are_not_actions(self):
        expected = [("id", c.VOTE, "A", "不同意", "条款需修订")]
        row = dict(
            taskInstanceId="id", activityName=c.VOTE, createUser="A", actionName="不同意", message="条款需修订"
        )
        st = dict(commentsTruncated=False, commentCount=2, comments=[dict(actionName="增加人员"), row])
        c.check_votes(st, expected, ["增加人员"])
        row["actionName"] = "同意"
        with self.assertRaisesRegex(d.f.Stop, "CONTRACT_SIGNATURES"):
            c.check_votes(st, expected, ["增加人员"])

    def test_revision_not_approved(self):
        data = dict(
            total=1,
            items=[dict(DOC_NO="A", AMOUNT=20, VERDICT="REVISE")],
            totals={"AMOUNT": dict(sum="20", total=20)},
        )
        c.ledger_check(data, {"A": (Decimal("20"), "REVISE")})
        with self.assertRaises(d.f.Stop):
            c.ledger_check(data, {"A": (Decimal("20"), "APPROVED")})

    def test_archive_skips_one_task(self):
        nodes = {c.ARCHIVE: {"id": "a"}, c.VOTE: {"id": "v"}}
        done = [("t", c.VOTE, "A", "同意", "同意文本")]
        history = dict(
            myTaskHistoryTruncated=False,
            myTaskHistory=[
                dict(taskInstanceId="t", activityDefinitionId="v", controlState="complete"),
                dict(taskInstanceId="z", activityDefinitionId="a", controlState="delete"),
            ],
        )
        c.check_history(history, done, nodes, "A", True)
        history["myTaskHistory"][1]["controlState"] = "complete"
        with self.assertRaisesRegex(d.f.Stop, "CONTRACT_HISTORY_MISMATCH"):
            c.check_history(history, done, nodes, "A", True)
