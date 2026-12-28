"""Read-only process comparison. Persist fingerprints, never raw designer data."""
import hashlib
import json
import re
from urllib.parse import unquote


def digest(value):
    data = json.dumps(value, ensure_ascii=False, sort_keys=True, separators=(",", ":"), allow_nan=False)
    return hashlib.sha256(data.encode()).hexdigest()


def decoded(value):
    if not isinstance(value, str):
        return value
    try:
        if value.startswith("%"):
            value = unquote(re.sub(r"%u([0-9A-Fa-f]{4})", r"%5Cu\1", value), errors="strict")
        return json.loads(value)
    except (ValueError, TypeError):
        return None


def attributes(obj):
    groups = {
        "route": ("routeTxt", "routeJSONObject", "routeType", "routeClazzName", "routeRef"),
        "forms": ("formSets", "operatingAuthorization", "formImpExps"),
        "events": ("executionListeners", "taskListeners"),
        "menus": ("commentModels",),
        "flows": ("incoming", "outgoing", "conditionExpression", "defaultSequenceFlow"),
        "revision": (
            "updateTime",
            "historyMaxVersion",
            "structureUpdateTime",
            "updateUser",
            "versionStatus",
            "versionNo",
        ),
    }
    rest = dict(obj)
    result = {}
    for group, keys in groups.items():
        subset = {k: rest.pop(k) for k in keys if k in rest}
        if subset:
            result[group] = digest(subset)
    result["other"] = digest(rest)
    return result


def fingerprint(content):
    result = {"document": {}, "elements": {}}
    document = {k: v for k, v in content.items() if k not in ("uuid", "elements")}
    props = decoded(document.get("processProperties"))
    if isinstance(props, dict):
        result["document"].update(attributes(props))
        document.pop("processProperties")
    result["document"]["top"] = digest(document)
    for key, element in content["elements"].items():
        fields = dict(element)
        groups = {}
        refs = fields.get("elements")
        if (
            fields.get("name") in ("verticalLane", "horizontalLane")
            and isinstance(refs, list)
            and all(isinstance(x, str) for x in refs)
        ):
            groups["laneMembers"] = digest(sorted(refs))
            groups["laneOrder"] = digest(fields.pop("elements"))
        attrs = fields.get("dataAttributes")
        if isinstance(attrs, list):
            values = [a for a in attrs if isinstance(a, dict) and a.get("name") == "AWSProperties"]
            if len(values) == 1:
                obj = decoded(values[0].get("value"))
                if isinstance(obj, dict):
                    groups.update(attributes(obj))
                    fields["dataAttributes"] = [
                        {k: v for k, v in a.items() if k != "value"} if a is values[0] else a for a in attrs
                    ]
        groups["shape"] = digest(fields)
        result["elements"][digest(key)] = groups
    result["canonical"] = digest({k: v for k, v in content.items() if k != "uuid"})
    return result


def explain(old, new):
    if not old or not new:
        return ["NO_DETAIL_BASELINE"]
    if old["canonical"] == new["canonical"]:
        return ["SAME_CONTENT"]
    labels = []

    def compare(a, b, prefix):
        for group in sorted(a.keys() | b.keys()):
            if group == "laneOrder" and a.get("laneMembers") != b.get("laneMembers"):
                continue
            if a.get(group) != b.get(group):
                labels.append(prefix + group)

    compare(old["document"], new["document"], "process.")
    a, b = old["elements"], new["elements"]
    for key in sorted(a.keys() | b.keys()):
        prefix = "element." + key[:12] + "."
        if key not in a:
            labels.append(prefix + "added")
        elif key not in b:
            labels.append(prefix + "removed")
        else:
            compare(a[key], b[key], prefix)
    if len(labels) > 30:
        return labels[:30] + ["TRUNCATED"]
    return labels or ["ENCODING_OR_UNCLASSIFIED"]


if __name__ == "__main__":
    import argparse
    from pathlib import Path

    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("before", type=Path)
    p.add_argument("after", type=Path)
    args = p.parse_args()
    pair = [json.loads(path.read_text(encoding="utf8")) for path in (args.before, args.after)]
    if (
        not pair[0].get("modelId")
        or pair[0]["modelId"] != pair[1].get("modelId")
        or any(r.get("modelType") != "PROCESS" for r in pair)
    ):
        p.error("EXPECTED_SAME_PROCESS")
    print(json.dumps(explain(*(fingerprint(row["content"]) for row in pair))))
