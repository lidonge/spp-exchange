#!/usr/bin/env python3
"""Compare settled scenario checkpoints, preserving engine traces for diagnosis."""

import argparse
from datetime import datetime, timedelta, timezone
from decimal import Decimal
import json
from pathlib import Path
import re
import sqlite3
import subprocess
import sys

PIN = "c246a3cf6d1662a2e6048fc7a247add3a91c767e"
FIELDS = ("step", "result", "orders", "balances", "depth", "fills", "events")
ZERO_FUNDING_CASE = "s09c-market-bid-ioc-freezes-zero"


def read_trace(path):
    return [json.loads(line) for line in path.read_text().splitlines() if line]


def normalize_number(value):
    return format(Decimal(value).normalize(), "f")


def historical(path, fixture):
    rows = read_trace(path)
    assert rows[0]["opexCommit"] == PIN and rows[0]["settle"] == "auto", path
    pairs = {pair["pair"]: pair for pair in fixture["pairs"]}
    default_symbol = next(iter(pairs))
    assets = {asset for symbol in pairs for asset in symbol.split("_")}
    balances = {
        f"{user}|{asset}": "0 / 0"
        for user in (*fixture["users"], "platform")
        for asset in sorted(assets)
    }
    depth = {symbol: {"bids": [], "asks": []} for symbol in pairs}
    orders = {}
    result, fills, events, step = "ACCEPT", [], [], 0
    reasons = {
        "ArithmeticException(price/quantity not a multiple of fraction)": "TICK",
        "InvalidQuantity(min/max order value)": "NOTIONAL",
        "InvalidOrderType": "TYPE",
        "SubmitOrderForbiddenByAccountant(balance<amount)": "BALANCE",
    }
    for row in rows[1:]:
        if "step" in row:
            if step:
                yield {
                    "step": step,
                    "result": result,
                    "orders": dict(orders),
                    "balances": dict(balances),
                    "fills": fills,
                    "events": ["trade " + fill for fill in fills] + events,
                    "depth": [
                        (symbol + " " if len(pairs) > 1 else "")
                        + " ".join((side, normalize_number(level["price"]), *level["orders"]))
                        for symbol, book in depth.items()
                        for side, levels in (("BID", book["bids"]), ("ASK", book["asks"]))
                        for level in levels
                    ],
                }
            if row["step"] == "end":
                break
            step, result, fills, events = row["step"], "ACCEPT", [], []
            continue
        match row.get("ev"):
            case "balance":
                for key, value in row["changed"].items():
                    balances[key] = " / ".join(normalize_number(value[x]) for x in ("main", "frozen"))
            case "order":
                for key, value in row["changed"].items():
                    orders[key] = f"{value['status']} {normalize_number(value['filled'])}"
            case "book":
                depth.update(row["changed"])
            case "gateway" if row["result"] == "rejected":
                result = "REJECT " + reasons[row["reason"]]
            case "engine.reject":
                result = "REJECT " + row["reason"]
            case "engine.cancel":
                symbol = fixture["commands"][step - 1].get("pair", default_symbol)
                quantity_tick = Decimal(pairs[symbol]["leftFraction"])
                qty = normalize_number(Decimal(row["remainedTicks"]) * quantity_tick)
                events.append(f"cancel {row['ouid']} {qty}")
            case "acct.trade":
                price, qty = normalize_number(row["makerPrice"]), normalize_number(row["qty"])
                fill = f"{row['taker']} {row['maker']} {price} {qty}"
                if Decimal(row["makerFee"]) or Decimal(row["takerFee"]):
                    fill += " ".join((
                        "", "makerFee", normalize_number(row["makerFee"]), row["makerFeeAsset"],
                        "takerFee", normalize_number(row["takerFee"]), row["takerFeeAsset"],
                    ))
                fills.append(fill)


def differences(reference, candidate):
    if len(reference) != len(candidate):
        return {("count", "steps"): (len(reference), len(candidate))}
    return {
        (index, key): (left[key], right[key])
        for index, (left, right) in enumerate(zip(reference, candidate), 1)
        for key in FIELDS
        if left[key] != right[key]
    }


def pinned_market_queries(opex_source, repository):
    path = (
        "market/market-ports/market-persister-postgres/src/main/kotlin/"
        f"co/nilin/opex/market/ports/postgres/dao/{repository}.kt"
    )
    source = subprocess.check_output(
        ["git", "-C", str(opex_source), "show", f"{PIN}:{path}"], text=True
    )
    return {
        method: query
        for query, method in re.findall(r'@Query\(\s*"""(.*?)"""\s*\)\s*fun (\w+)', source, re.S)
    }


def public_depth(fixture, opex_source):
    """Execute the pinned depth queries on projected OPEX state using integer tick units."""
    sql_by_method = pinned_market_queries(opex_source, "OrderRepository")
    queries = {}
    for side, order in (("BID", "Descending"), ("ASK", "Ascending")):
        name = f"findBySymbolAndDirectionAndStatusSort{order}ByPrice"
        queries[side] = sql_by_method[name].replace(":statuses", ":new, :partial")
    pairs = {pair["pair"]: pair for pair in fixture["pairs"]}
    default_pair = next(iter(pairs))
    commands = {cmd["ref"]: cmd for cmd in fixture["commands"] if cmd["op"] == "new"}

    def observe(orders):
        conn = sqlite3.connect(":memory:")
        try:
            conn.executescript("""
                CREATE TABLE orders(ouid TEXT PRIMARY KEY, symbol TEXT, side TEXT, status INTEGER,
                                    price INTEGER, quantity INTEGER);
                CREATE TABLE open_orders(ouid TEXT PRIMARY KEY, executed_quantity INTEGER);
            """)
            for ref, state in orders.items():
                status, filled = state.split()
                if status not in ("NEW", "PARTIALLY_FILLED"):
                    continue
                order = commands[ref]
                symbol = order.get("pair", default_pair)
                pair = pairs[symbol]
                price_tick = Decimal(pair["rightFraction"])
                qty_tick = Decimal(pair["leftFraction"])
                price = (Decimal(order["price"]) / price_tick).to_integral_exact()
                quantity = (Decimal(order["qty"]) / qty_tick).to_integral_exact()
                executed = (Decimal(filled) / qty_tick).to_integral_exact()
                conn.execute("INSERT INTO orders VALUES (?, ?, ?, ?, ?, ?)",
                             (ref, symbol, order["side"], 1 if status == "NEW" else 4, int(price), int(quantity)))
                conn.execute("INSERT INTO open_orders VALUES (?, ?)", (ref, int(executed)))
            result = {}
            for symbol, pair in pairs.items():
                price_tick = Decimal(pair["rightFraction"])
                qty_tick = Decimal(pair["leftFraction"])
                result[symbol] = [
                    f"{side} {normalize_number(price * price_tick)} {normalize_number(qty * qty_tick)}"
                    for side, sql in queries.items()
                    for price, qty in conn.execute(sql, {
                        "symbol": symbol, "direction": side, "new": 1, "partial": 4,
                        "limit": fixture["depthLimit"],
                    })
                ]
            return result
        finally:
            conn.close()

    return observe


def trade_history(fixture, checkpoints):
    history = {pair["pair"]: [] for pair in fixture["pairs"]}
    default = next(iter(history))
    for command, checkpoint in zip(fixture["commands"], checkpoints, strict=True):
        symbol = command.get("pair", default)
        for fill in checkpoint["fills"]:
            _, _, price, quantity, *_ = fill.split()
            value = normalize_number(Decimal(price) * Decimal(quantity))
            history[symbol].append(f"{fill} quoteAmount {value}")
        yield {
            market: list(reversed(fills[-fixture["tradeLimit"]:]))
            for market, fills in history.items()
        }


def market_statistics(fixture, checkpoints, opex_source):
    """Replay the pinned ticker and OHLC SQL on the oracle's fills and the fixture clock."""
    sql = pinned_market_queries(opex_source, "TradeRepository")
    ticker = (sql["tradeTickerBySymbol"]
              .replace("sum(matched_price * matched_quantity)/", "1.0 * sum(matched_price * matched_quantity)/")
              .replace("/(select matched_price from first_trade)", "/(1.0 * (select matched_price from first_trade))")
              .replace("order by create_date limit", "order by create_date, id limit")
              .replace("order by create_date desc limit", "order by create_date desc, id desc limit"))
    candles = sql["candleData"].replace("ORDER BY t.create_date\n", "ORDER BY t.create_date, t.id\n")
    config = fixture["statistics"]
    pairs = {pair["pair"]: pair for pair in fixture["pairs"]}
    default = next(iter(pairs))
    epoch = datetime(1970, 1, 1, tzinfo=timezone.utc)
    microsecond = timedelta(microseconds=1)

    def micros(value):
        stamp = datetime.fromisoformat(value.replace("Z", "+00:00"))
        return (stamp - epoch) // microsecond

    first = (micros(config["firstCandle"]) // 60_000_000) * 60_000_000
    interval = config["candleSeconds"] * 1_000_000
    periods = [(first + i * interval, first + (i + 1) * interval) for i in range(config["candleCount"])]
    # Supply the pinned interval_generator's fixed-UTC fixture rows to the PostgreSQL window query.
    candle_window = "WITH limited_intervals(start_time, end_time) AS (VALUES {}) , ".format(
        ", ".join(f"({start}, {end})" for start, end in periods)
    ) + candles[candles.index("bucketed_trades AS"):]
    conn = sqlite3.connect(":memory:")
    conn.row_factory = sqlite3.Row
    try:
        conn.executescript("""
            CREATE TABLE trades(id INTEGER PRIMARY KEY, symbol TEXT, matched_price INTEGER,
                                matched_quantity INTEGER, create_date INTEGER);
            CREATE TABLE orders(ouid TEXT PRIMARY KEY, symbol TEXT, side TEXT, price INTEGER, create_date INTEGER);
            CREATE TABLE open_orders(ouid TEXT PRIMARY KEY);
        """)
        for command, checkpoint in zip(fixture["commands"], checkpoints, strict=True):
            symbol = command.get("pair", default)
            price_tick = Decimal(pairs[symbol]["rightFraction"])
            quantity_tick = Decimal(pairs[symbol]["leftFraction"])
            for trade in checkpoint["fills"]:
                _, _, price, quantity, *_ = trade.split()
                conn.execute(
                    "INSERT INTO trades(symbol,matched_price,matched_quantity,create_date) VALUES (?,?,?,?)",
                    (symbol, int(Decimal(price) / price_tick), int(Decimal(quantity) / quantity_tick),
                     micros(command["at"])),
                )
            reports = {}
            for market, pair in pairs.items():
                price_tick = Decimal(pair["rightFraction"])
                quantity_tick = Decimal(pair["leftFraction"])

                def amount(value, scale):
                    return normalize_number(Decimal(str(value or 0)) * scale)

                tick = conn.execute(ticker, {"symbol": market, "date": micros(config["tickerSince"])}).fetchone()
                if tick is None:
                    summary = None
                else:
                    summary = {
                        "open": amount(tick["open_price"], price_tick),
                        "high": amount(tick["high_price"], price_tick),
                        "low": amount(tick["low_price"], price_tick),
                        "last": amount(tick["last_price"], price_tick),
                        "lastQuantity": amount(tick["last_qty"], quantity_tick),
                        "volume": amount(tick["volume"], quantity_tick),
                        "weightedPrice": amount(tick["weighted_avg_price"], price_tick),
                        "priceChange": amount(tick["price_change"], price_tick),
                        "priceChangePercent": normalize_number(str(tick["price_change_percent"])),
                        "tradeCount": tick["count"],
                    }
                bars = [{
                    "openTime": row["open_time"], "closeTime": row["close_time"], "tradeCount": row["trades"],
                    "open": amount(row["open"], price_tick), "close": amount(row["close"], price_tick),
                    "high": amount(row["high"], price_tick), "low": amount(row["low"], price_tick),
                    "volume": amount(row["volume"], quantity_tick),
                } for row in conn.execute(candle_window, {"symbol": market})]
                reports[market] = {"ticker": summary, "candles": bars}
            yield reports
    finally:
        conn.close()


def adjudicate(case, observed):
    if case == ZERO_FUNDING_CASE:
        return observed == zero_funding_difference()
    elif case in ("s11-unsupported-constraints", "s2-fok-rejection", "s09d-market-gtc-and-no-liquidity"):
        expected_rejected_rows = {
            "s11-unsupported-constraints": {2: {"b1"}},
            "s2-fok-rejection": {
                2: {"fok-bid-crossing"}, 3: {"fok-bid-crossing"},
                4: {"fok-bid-crossing", "fok-ask-crossing"},
            },
            "s09d-market-gtc-and-no-liquidity": {1: {"a1"}, 2: {"a1"}},
        }[case]
        if observed.keys() != {(step, "orders") for step in expected_rejected_rows}:
            return False
        return all(
            left == right | dict.fromkeys(expected_rejected_rows[step], "REJECTED 0")
            and right.keys().isdisjoint(expected_rejected_rows[step])
            for (step, _), (left, right) in observed.items()
        )
    else:
        expected = {}
    return observed == expected


def zero_funding_difference():
    target_balances = {
        "alice|BTC": "9 / 1", "alice|USDT": "0 / 0", "bob|BTC": "0 / 0",
        "bob|USDT": "10000 / 0", "platform|BTC": "0 / 0", "platform|USDT": "0 / 0",
    }
    return {
        (2, "result"): ("ACCEPT", "REJECT MARKET_BUY_UNAVAILABLE"),
        (2, "orders"): ({"a1": "FILLED 1", "b1": "FILLED 1"}, {"a1": "NEW 0"}),
        (2, "balances"): (target_balances | {"alice|BTC": "9 / 0", "bob|BTC": "1 / 0"}, target_balances),
        (2, "depth"): ([], ["ASK 100 a1:1"]),
        (2, "fills"): (["b1 a1 100 1"], []),
        (2, "events"): (["trade b1 a1 100 1"], []),
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("cases", type=Path)
    parser.add_argument("golden", type=Path)
    parser.add_argument("traces", type=Path)
    parser.add_argument("--historical-only", action="store_true", help="compare target to stored OPEX traces")
    parser.add_argument("--opex-source", type=Path, default=Path(__file__).resolve().parent.parent / "src")
    args = parser.parse_args()
    clean = True
    print("| Case | OPEX regeneration | S++ equivalence |")
    print("|---|---|---|")
    for case in (args.cases / "index.txt").read_text().splitlines():
        original = args.golden / "golden" / f"{case}.trace"
        fixture_path = args.cases / f"{case}.json"
        if not fixture_path.exists():
            fixture_path = args.golden / "scenarios" / f"{case}.json"
        fixture = json.loads(fixture_path.read_text())
        baseline = list(historical(original, fixture)) if original.exists() else None
        observed_file = args.traces / f"{case}.opex.trace"
        target_file = args.traces / f"{case}.oqe.trace"
        if args.historical_only:
            if baseline is None:
                print(f"| {case} | not run | no historical OPEX trace |")
                continue
            oracle, oracle_status = baseline, "stored"
        else:
            oracle = read_trace(observed_file)
            if len(oracle) != len(fixture["commands"]):
                raise ValueError(f"{case}: OPEX command count differs")
            regeneration_diff = differences(baseline, oracle) if baseline is not None else {}
            oracle_status = "drift" if regeneration_diff else "matched" if baseline else "new"
            if regeneration_diff:
                print(f"{case} OPEX regeneration drift {regeneration_diff}", file=sys.stderr)
                clean = False
        target = read_trace(target_file)
        observed = differences(oracle, target)
        if fixture.get("publicIdentities") and not args.historical_only:
            for step, (left, right) in enumerate(zip(oracle, target), 1):
                if "publicIdentities" not in left or left["publicIdentities"] != right.get("publicIdentities"):
                    observed[step, "publicIdentities"] = left.get("publicIdentities"), right.get("publicIdentities")
        if "depthLimit" in fixture and len(oracle) == len(target):
            depth = public_depth(fixture, args.opex_source)
            for step, (left, right) in enumerate(zip(oracle, target), 1):
                expected_depth = depth(left["orders"])
                if expected_depth != right.get("publicDepth"):
                    observed[step, "publicDepth"] = expected_depth, right.get("publicDepth")
        if "tradeLimit" in fixture and len(oracle) == len(target):
            for step, (expected_history, right) in enumerate(zip(trade_history(fixture, oracle), target), 1):
                if expected_history != right.get("tradeHistory"):
                    observed[step, "tradeHistory"] = expected_history, right.get("tradeHistory")
        if "statistics" in fixture and len(oracle) == len(target):
            for step, (reports, right) in enumerate(zip(market_statistics(fixture, oracle, args.opex_source), target), 1):
                if reports != right.get("marketStatistics"):
                    observed[step, "marketStatistics"] = reports, right.get("marketStatistics")
        exact = adjudicate(case, observed)
        status = "match" if not observed and exact else "recorded difference" if exact else "difference"
        if exact and case == ZERO_FUNDING_CASE:
            status = "recorded upstream zero-funding defect"
        print(f"| {case} | {oracle_status} | {status} |")
        if observed:
            print(f"{case} {observed}", file=sys.stderr)
        clean &= exact
    return 0 if clean else 1


if __name__ == "__main__":
    raise SystemExit(main())
