#!/usr/bin/env python3
"""Compare the business state and replies of a wallet replay."""

import json
from pathlib import Path
import sys

from compare_custody import read_rows


def main(case_path, traces):
    fixture = json.loads(case_path.read_text())
    provenance, *oracle = read_rows(traces / f"{case_path.stem}.opex.trace")
    if provenance != {"opexCommit": fixture["opexCommit"]}:
        raise ValueError(f"unexpected OPEX oracle revision: {provenance}")
    target = read_rows(traces / f"{case_path.stem}.oqe.trace")
    checkpoints = fixture["checkpoints"]
    if len(oracle) != len(checkpoints) or len(target) != len(checkpoints):
        raise ValueError("wallet checkpoint count differs")
    print("| Checkpoint | OPEX | S++ | Comparison |")
    print("|---|---|---|---|")
    matches = 0
    for checkpoint, left, right in zip(checkpoints, oracle, target, strict=True):
        name = checkpoint["id"]
        if left["id"] != name or right["id"] != name:
            raise ValueError(f"unexpected checkpoint at {name}")
        skip = checkpoint.get("classifiedWalletOwner")
        if skip:  # classified: the oracle harness has no Spring @Transactional proxy, so a failed transfer keeps its receiver wallet
            for row in (left, right):
                state = row.get("state")
                if state:
                    state["wallets"] = [w for w in state["wallets"] if not w.startswith(skip + "|")]
        note = left.pop("classified", None)  # oracle row marked: the original query fails (500) and the row holds the intended result
        differences = {field: (left.get(field), right.get(field))
                       for field in sorted(left.keys() | right.keys())
                       if field not in left or field not in right or left[field] != right[field]}
        if differences:
            print(f"{name}: {differences}", file=sys.stderr)
        else:
            matches += 1
        comparison = ", ".join(differences) if differences else (f"match (classified {note})" if note else "match (classified)" if skip else "match")
        print(f"| {name} | {left['result']} | {right['result']} | {comparison} |")
    return int(matches != len(checkpoints))


if __name__ == "__main__":
    raise SystemExit(main(*(Path(argument) for argument in sys.argv[1:])))
