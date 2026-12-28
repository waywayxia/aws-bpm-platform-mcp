"""Compare contract metadata, input/output schemas and hints. No network access or runtime login."""
import argparse
import json
from pathlib import Path

root = Path(__file__).resolve().parents[1]
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("skill", type=Path, help="Skill root containing references/")
args = parser.parse_args()
failed = False
for target, edition in [("aws63", "63ga"), ("aws7", "7ga")]:
    a = json.loads((root / "contracts" / (target + ".json")).read_text(encoding="utf8"))
    b = json.loads((args.skill / "references" / edition / "tools.json").read_text(encoding="utf8"))
    changed = sorted(k for k in a.keys() | b.keys() if a.get(k) != b.get(k))
    print(target, len(a), "tools, differences:", changed)
    failed |= bool(changed)
    left = root / "contracts" / (target + "-schemas.json")
    right = args.skill / "references" / edition / "schemas.json"
    if not right.is_file():
        print(target, "missing Skill schemas")
        failed = True
        continue
    x, y = (json.loads(path.read_text(encoding="utf8")) for path in (left, right))
    different = sorted(
        k
        for k in a.keys() | x.keys() | y.keys()
        if k not in a
        or k not in x
        or k not in y
        or json.dumps(x[k], sort_keys=True) != json.dumps(y[k], sort_keys=True)
    )
    print(target, len(x), "schemas, differences:", different)
    failed |= bool(different)
raise SystemExit(int(failed))
