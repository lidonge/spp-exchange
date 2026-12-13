#!/usr/bin/env python3
"""Compare the fake-custody lifecycle and callback replies."""
import json
from pathlib import Path
import sys

CALLBACK_REPLIES = {
    "payment-callback-exact-replay": "DUPLICATE_KEY",
    "payment-callback-conflicting-payload": "BadRequest",
    "withdraw-unauthorized-cancel": "Forbidden",
    "provider-payout-identical-replay-after-done": "WithdrawCannotBeDone",
}


def read_rows(path):
    return [json.loads(line) for line in path.read_text().splitlines() if line]


def main(fixture_file, traces):
    checkpoints = json.loads(fixture_file.read_text())["checkpoints"]
    oracle = read_rows(traces / "s6-fake-custody.opex.trace")
    target = read_rows(traces / "s6-fake-custody.oqe.trace")
    if len(checkpoints) != len(oracle) or len(checkpoints) != len(target):
        raise ValueError("custody checkpoint count differs")
    print("| Checkpoint | OPEX | S++ | Evidence |")
    print("|---|---|---|---|")
    okay = True
    for fixture, left, right in zip(checkpoints, oracle, target, strict=True):
        name, expected = fixture["id"], fixture["expected"]
        wanted = CALLBACK_REPLIES.get(name, expected.get("withdrawStatus", "DONE"))
        failed = []
        if left["id"] != name or right["id"] != name:
            failed.append("checkpoint identity")
        if left["result"] != wanted or right["result"] != wanted:
            failed.append("reply")
        for key in ("balances", "withdrawStatus", "withdrawAmount", "appliedFee", "depositRows", "payouts"):
            if left[key] != right[key]:
                failed.append(key)
        fields = {
            "balances": "balances", "withdrawStatus": "withdrawStatus", "withdrawAmount": "withdrawAmount",
            "appliedFee": "appliedFee", "depositRowsByReference": "depositRows", "depositEventsByReference": "depositEvents",
            "providerPayoutsByReference": "payouts",
        }
        for expected_key, observed_key in fields.items():
            if expected_key in expected and left[observed_key] != expected[expected_key]:
                failed.append(f"oracle {expected_key}")
        if "sourceGeneratedTransferReference" in expected:
            if left["transferReferences"] != [expected["sourceGeneratedTransferReference"]]:
                failed.append("oracle settlement reference")
        if name in CALLBACK_REPLIES and left["transferReferences"]:
            failed.append("oracle transferred on retry or rejection")
        status = ", ".join(failed) if failed else "match"
        print(f"| {name} | {left['result']} | {right['result']} | {status} |")
        okay &= not failed
    return 0 if okay else 1


if __name__ == "__main__":
    raise SystemExit(main(*(Path(argument) for argument in sys.argv[1:])))
