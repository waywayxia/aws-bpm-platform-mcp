import copy
import json
from pathlib import Path
import sys
from unittest import TestCase
from urllib.parse import quote

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "examples"))
from process_drift_7 import fingerprint, explain


class DriftTests(TestCase):
    def setUp(self):
        self.base = {
            "uuid": "first",
            "processProperties": '{"versionNo":1}',
            "elements": {
                "private-id": {"name": "verticalLane", "elements": ["a", "b"]},
                "a": {
                    "name": "userTask",
                    "dataAttributes": [
                        {
                            "name": "AWSProperties",
                            "value": quote(
                                json.dumps({"routeTxt": {"users": ["private-user"]}, "formSets": [1]})
                            ),
                        }
                    ],
                },
            },
        }

    def changes(self, update):
        before = copy.deepcopy(self.base)
        new = copy.deepcopy(self.base)
        update(new)
        original = fingerprint(self.base)
        self.assertEqual(self.base, before)
        self.assertNotIn("private", json.dumps(original))
        return explain(original, fingerprint(new))

    def test_order(self):
        self.assertEqual(
            self.changes(
                lambda obj: obj.update(
                    uuid="second", elements=dict(reversed(list(obj["elements"].items())))
                )
            ),
            ["SAME_CONTENT"],
        )
        self.assertTrue(
            self.changes(lambda obj: obj["elements"]["private-id"]["elements"].reverse())[0].endswith(
                ".laneOrder"
            )
        )
        self.assertTrue(
            self.changes(lambda obj: obj["elements"]["private-id"]["elements"].append("c"))[0].endswith(
                ".laneMembers"
            )
        )

    def test_sensitive_changes(self):
        changed = self.changes(
            lambda obj: obj["elements"]["a"]["dataAttributes"][0].update(
                value='{"routeTxt":{},"formSets":[],"executionListeners":[1],"commentModels":[1]}'
            )
        )
        self.assertEqual({x.split(".")[-1] for x in changed}, {"forms", "route", "events", "menus"})
        self.assertEqual(
            self.changes(lambda obj: obj.update(processProperties='{"versionNo":2}')), ["process.revision"]
        )

    def test_legacy_and_deleted(self):
        self.assertEqual(explain(None, fingerprint(self.base)), ["NO_DETAIL_BASELINE"])
        self.assertTrue(self.changes(lambda obj: obj["elements"].pop("a"))[0].endswith(".removed"))
