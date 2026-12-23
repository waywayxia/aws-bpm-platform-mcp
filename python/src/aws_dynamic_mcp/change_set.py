"""Crash-safe orchestration for explicitly compensatable model updates.

The engine journals intent before each write and verifies through a caller supplied
read-back adapter. It never publishes, deletes, or guesses compensation payloads.
"""
from __future__ import annotations

import fcntl
import hashlib
import json
import os
import tempfile
from contextlib import contextmanager
from pathlib import Path
from typing import Any, Protocol


class ChangeSetError(RuntimeError):
    pass


class Adapter(Protocol):
    def read(self, model_type: str, model_id: str) -> dict[str, Any]: ...
    def apply(self, model_type: str, model_id: str, patch: dict[str, Any]) -> dict[str, Any]: ...


def digest(value: Any) -> str:
    raw = json.dumps(value, ensure_ascii=False, sort_keys=True, separators=(",", ":")).encode()
    return hashlib.sha256(raw).hexdigest()


def _matches(actual: Any, expected: Any) -> bool:
    if isinstance(expected, dict):
        if not isinstance(actual, dict):
            return False
        for key, value in expected.items():
            if key == "$columnsByField":
                columns = actual.get("columns", [])
                by_field = {str(row.get("field")): row for row in columns if isinstance(row, dict)}
                if not all(field in by_field and _matches(by_field[field], spec) for field, spec in value.items()):
                    return False
            elif key not in actual or not _matches(actual[key], value):
                return False
        return True
    if isinstance(expected, list):
        return actual == expected
    return actual == expected


class ChangeSet:
    """Run a manifest with dependency checks and durable per-step checkpoints.

    Manifest keys: id, appId, preconditions, steps. Each step has id, modelType,
    modelId, expectedBefore, patch, expectedAfter, and rollbackPatch. Compensation
    payloads are deliberately authored and reviewed instead of synthesized.
    """
    def __init__(self, manifest: dict[str, Any], state_dir: str | Path, adapter: Adapter):
        self.manifest = manifest
        self.adapter = adapter
        self.root = Path(state_dir)
        self.root.mkdir(mode=0o700, parents=True, exist_ok=True)
        os.chmod(self.root, 0o700)
        self.path = self.root / f"{manifest['id']}.json"
        self.lock_path = self.root / f"{manifest['id']}.lock"
        self.manifest_hash = digest(manifest)
        self._validate()

    def _validate(self) -> None:
        if not self.manifest.get("id") or not self.manifest.get("appId"):
            raise ChangeSetError("manifest requires id and appId")
        steps = self.manifest.get("steps")
        if not isinstance(steps, list) or not steps:
            raise ChangeSetError("manifest requires non-empty steps")
        ids = [s.get("id") for s in steps]
        if any(not x for x in ids) or len(ids) != len(set(ids)):
            raise ChangeSetError("step ids must be unique and non-empty")
        by_id = {step["id"]: step for step in steps}
        for step in steps:
            for key in ("modelType", "modelId", "expectedBefore", "patch", "expectedAfter", "rollbackPatch"):
                if key not in step:
                    raise ChangeSetError(f"step {step.get('id')} missing {key}")
            if step["modelType"] not in {"BO", "DW", "PROCESS"}:
                raise ChangeSetError("only BO, DW, PROCESS discover snapshots can be compensated by this adapter")
            dependencies = step.get("dependsOn", [])
            if not isinstance(dependencies, list) or any(dep not in by_id or dep == step["id"] for dep in dependencies):
                raise ChangeSetError(f"invalid dependencies for {step['id']}")
        self._ordered_steps()  # detects dependency cycles

    def _ordered_steps(self) -> list[dict[str, Any]]:
        by_id = {step["id"]: step for step in self.manifest["steps"]}
        result, visiting, visited = [], set(), set()
        def visit(step_id):
            if step_id in visiting:
                raise ChangeSetError("dependency cycle in change set")
            if step_id in visited:
                return
            visiting.add(step_id)
            for dep in by_id[step_id].get("dependsOn", []):
                visit(dep)
            visiting.remove(step_id)
            visited.add(step_id)
            result.append(by_id[step_id])
        for step in self.manifest["steps"]:
            visit(step["id"])
        return result

    @contextmanager
    def _lock(self):
        fd = os.open(self.lock_path, os.O_CREAT | os.O_RDWR, 0o600)
        try:
            fcntl.flock(fd, fcntl.LOCK_EX)
            yield
        finally:
            fcntl.flock(fd, fcntl.LOCK_UN)
            os.close(fd)

    def _save(self, state: dict[str, Any]) -> None:
        fd, temp = tempfile.mkstemp(prefix=".checkpoint-", dir=self.root)
        try:
            os.fchmod(fd, 0o600)
            with os.fdopen(fd, "w", encoding="utf-8") as stream:
                json.dump(state, stream, ensure_ascii=False, indent=2)
                stream.flush()
                os.fsync(stream.fileno())
            os.replace(temp, self.path)
            os.chmod(self.path, 0o600)
        finally:
            if os.path.exists(temp):
                os.unlink(temp)

    def _load(self) -> dict[str, Any] | None:
        if not self.path.exists():
            return None
        state = json.loads(self.path.read_text(encoding="utf-8"))
        if state.get("manifestHash") != self.manifest_hash:
            raise ChangeSetError("manifest changed since baseline; refusing resume")
        return state

    def _read(self, step: dict[str, Any]) -> dict[str, Any]:
        return self.adapter.read(step["modelType"], step["modelId"])

    def _assert_expectation(self, step: dict[str, Any], key: str) -> dict[str, Any]:
        current = self._read(step)
        content = current.get("content", current)
        if not _matches(content, step[key]):
            raise ChangeSetError(f"{step['id']}: live model does not match {key}; refusing write")
        return current

    def _baseline(self) -> dict[str, Any]:
        rows = {}
        for guard in self.manifest.get("preconditions", []):
            actual = self.adapter.read(guard["modelType"], guard["modelId"])
            if actual.get("checksum") != guard["checksum"]:
                raise ChangeSetError(f"precondition changed: {guard['modelType']} {guard['modelId']}")
            rows[f"{guard['modelType']}:{guard['modelId']}"] = actual
        for step in self.manifest["steps"]:
            key = f"{step['modelType']}:{step['modelId']}"
            if key not in rows:
                rows[key] = self._read(step)
        return {"changeSetId": self.manifest["id"], "appId": self.manifest["appId"],
                "manifestHash": self.manifest_hash, "baseline": rows,
                "steps": {s["id"]: {"status": "PENDING", "attempts": 0} for s in self.manifest["steps"]}}

    @staticmethod
    def _public_state(state: dict[str, Any]) -> dict[str, Any]:
        visible = ("status", "attempts", "beforeChecksum", "afterChecksum", "result")
        return {"changeSetId": state.get("changeSetId"), "appId": state.get("appId"),
                "status": state.get("status", "IN_PROGRESS"),
                "steps": {key: {name: value[name] for name in visible if name in value}
                          for key, value in state.get("steps", {}).items()}}

    def status(self) -> dict[str, Any]:
        with self._lock():
            state = self._load()
            return self._public_state(state) if state else {"changeSetId": self.manifest["id"], "status": "NOT_STARTED"}

    def _guards(self, state):
        for guard in self.manifest.get("preconditions", []):
            key = f"{guard['modelType']}:{guard['modelId']}"
            current = self._read(guard)
            if current.get("checksum") != state["baseline"][key]["checksum"]:
                raise ChangeSetError(f"precondition drift since baseline: {key}")

    @staticmethod
    def _checksum(snapshot):
        return snapshot.get("checksum") or digest(snapshot.get("content", snapshot))

    def _verify_checkpoint(self, step, expected):
        live = self._assert_expectation(step, "expectedAfter")
        if self._checksum(live) != expected:
            raise ChangeSetError(f"{step['id']}: model drift after verified write")

    def apply(self, *, stop_after: str | None = None) -> dict[str, Any]:
        """Execute/resume. stop_after is an intentional crash-window test hook."""
        with self._lock():
            state = self._load() or self._baseline()
            self._guards(state)
            ordered = self._ordered_steps()
            # Later steps can supersede an earlier postcondition on the same model.
            # Only the latest started step per model describes its current state.
            latest = {}
            for step in ordered:
                status = state["steps"][step["id"]]["status"]
                if status not in {"APPLIED", "PENDING", "APPLYING", "UNCERTAIN"}:
                    raise ChangeSetError(f"{step['id']}: cannot resume apply from {status}")
                if status != "PENDING":
                    latest[(step["modelType"], step["modelId"])] = step
            for step in latest.values():
                row = state["steps"][step["id"]]
                if row["status"] == "APPLIED":
                    self._verify_checkpoint(step, row["afterChecksum"])
            self._save(state)
            for step in ordered:
                row = state["steps"][step["id"]]
                if row["status"] == "APPLIED":
                    continue
                self._guards(state)
                target = (step["modelType"], step["modelId"])
                if row["status"] in {"APPLYING", "UNCERTAIN"}:
                    live = self._read(step)
                    current_content = live.get("content", live)
                    if _matches(current_content, step["expectedAfter"]):
                        row.update(status="APPLIED", afterChecksum=self._checksum(live))
                        self._save(state)
                        continue
                    if (not _matches(current_content, step["expectedBefore"])
                            or self._checksum(live) != row["beforeChecksum"]):
                        row["status"] = "CONFLICT"
                        self._save(state)
                        raise ChangeSetError(f"{step['id']}: interrupted write left an unknown live state; refusing retry")
                    current = live
                else:
                    current = self._assert_expectation(step, "expectedBefore")
                    prior = latest.get(target)
                    expected = (state["steps"][prior["id"]]["afterChecksum"] if prior else
                                self._checksum(state["baseline"][":".join(target)]))
                    if self._checksum(current) != expected:
                        raise ChangeSetError(f"{step['id']}: model drift before write")
                latest[target] = step
                row["status"] = "APPLYING"
                row["attempts"] += 1
                row["beforeChecksum"] = current.get("checksum") or digest(current.get("content", current))
                self._save(state)
                result = self.adapter.apply(step["modelType"], step["modelId"], step["patch"])
                if result.get("status") not in ("APPLIED", "OK", "SAVED"):
                    row["status"] = "UNCERTAIN"
                    row["result"] = {k: result.get(k) for k in ("status", "saved", "published", "errors")}
                    self._save(state)
                    raise ChangeSetError(f"{step['id']}: apply not confirmed; inspect live state before resume")
                after = self._assert_expectation(step, "expectedAfter")
                row.update(status="APPLIED", afterChecksum=after.get("checksum") or digest(after.get("content", after)))
                row["result"] = {k: result.get(k) for k in ("status", "saved", "published")}
                self._save(state)
                if stop_after == step["id"]:
                    raise ChangeSetError(f"intentional interruption after {step['id']}")
            state["status"] = "APPLIED"
            self._save(state)
            return self._public_state(state)

    def rollback(self, step_ids: list[str]) -> dict[str, Any]:
        """Compensate selected completed steps in reverse manifest order."""
        unknown = set(step_ids) - {s["id"] for s in self.manifest["steps"]}
        if unknown:
            raise ChangeSetError(f"unknown steps: {sorted(unknown)}")
        with self._lock():
            state = self._load()
            if not state:
                raise ChangeSetError("no saved baseline; nothing to roll back")
            ordered = self._ordered_steps()
            selected = set(step_ids)
            descendants = {step_id: set() for step_id in state["steps"]}
            self._guards(state)
            for candidate in reversed(ordered):
                for dependency in candidate.get("dependsOn", []):
                    descendants[dependency].add(candidate["id"])
                    descendants[dependency].update(descendants[candidate["id"]])
            for step_id in selected:
                blockers = descendants[step_id] - selected
                if any(state["steps"][child]["status"] not in {"PENDING", "ROLLED_BACK"} for child in blockers):
                    raise ChangeSetError(f"cannot roll back {step_id} while dependent steps remain applied")
            for step in reversed(ordered):
                if step["id"] not in step_ids:
                    continue
                row = state["steps"][step["id"]]
                if row["status"] == "ROLLED_BACK":
                    continue
                self._guards(state)
                if row["status"] in {"ROLLING_BACK", "ROLLBACK_UNCERTAIN"}:
                    live = self._read(step)
                    current = live.get("content", live)
                    if _matches(current, step["expectedBefore"]) and self._checksum(live) == row["beforeChecksum"]:
                        row["status"] = "ROLLED_BACK"
                        self._save(state)
                        continue
                    if not _matches(current, step["expectedAfter"]) or self._checksum(live) != row["afterChecksum"]:
                        row["status"] = "ROLLBACK_CONFLICT"
                        self._save(state)
                        raise ChangeSetError(f"{step['id']}: interrupted rollback left an unknown live state")
                elif row["status"] != "APPLIED":
                    raise ChangeSetError(f"{step['id']}: only verified APPLIED steps can be rolled back")
                else:
                    self._verify_checkpoint(step, row["afterChecksum"])
                state["status"] = "ROLLING_BACK"
                row["status"] = "ROLLING_BACK"
                self._save(state)
                result = self.adapter.apply(step["modelType"], step["modelId"], step["rollbackPatch"])
                if result.get("status") not in ("APPLIED", "OK", "SAVED"):
                    row["status"] = "ROLLBACK_UNCERTAIN"
                    self._save(state)
                    raise ChangeSetError(f"{step['id']}: rollback uncertain; inspect live state")
                restored = self._assert_expectation(step, "expectedBefore")
                if self._checksum(restored) != row["beforeChecksum"]:
                    row["status"] = "ROLLBACK_CONFLICT"
                    self._save(state)
                    raise ChangeSetError(f"{step['id']}: rollback did not restore baseline checksum")
                row["status"] = "ROLLED_BACK"
                self._save(state)
            state["status"] = "ROLLED_BACK" if all(v["status"] in ("PENDING", "ROLLED_BACK") for v in state["steps"].values()) else "PARTIAL"
            self._save(state)
            return self._public_state(state)
