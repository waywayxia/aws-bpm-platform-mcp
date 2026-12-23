"""Compare contract metadata only. No network access or runtime login."""
import argparse
import json
from pathlib import Path

root = Path(__file__).resolve().parents[1]
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('skill', type=Path, help='Skill root containing references/')
args = parser.parse_args()
failed = False
for target, edition in [('aws63', '63ga'), ('aws7', '7ga')]:
    a = json.loads((root / 'contracts' / (target + '.json')).read_text(encoding='utf8'))
    b = json.loads((args.skill / 'references' / edition / 'tools.json').read_text(encoding='utf8'))
    changed = sorted(k for k in a.keys() | b.keys() if a.get(k) != b.get(k))
    print(target, len(a), 'tools, differences:', changed)
    failed |= bool(changed)
raise SystemExit(int(failed))
