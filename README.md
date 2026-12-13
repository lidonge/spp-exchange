# S++ Exchange

S++ Exchange, rebuilt from the open-source [OPEX](https://github.com/opexdev/core) exchange.

The business rules of a spot exchange are written in S++. They cover order admission, price-time matching, fees, balance holds and releases, wallet and payment history, and accountant events. The S++ is checked against the recorded behaviour of OPEX. Technology choices (database, transaction mode, query bindings) sit in separate APP and PHY files.

This is the open part of the project. It builds and runs on S++ Community, in one process, with an embedded H2 database.

## What is included

| Path | What it holds |
| --- | --- |
| `spp/trading/` | The trading core: markets, limit and market orders, matching, fees, deposits and withdrawals (`opex.spp`, `opex.app`, `opex.phy`). |
| `spp/wallethistory/`, `spp/walletlegacyhistory/`, `spp/walletvaluation/`, `spp/walletwithdraw/`, `spp/walletstats/` | Wallet history, summaries, valuation, withdraw detail and limits. |
| `spp/apiactivity/`, `spp/apipayments/`, `spp/apiswapcount/` | Read services of the public API: user activity, payment history, swap counts. |
| `spp/accountantevents/`, `spp/accountantpricing/` | Accountant event routing and the currency price job. |
| `tests/` | One small Java driver per domain. It replays a case file on the generated code. |
| `cases/`, `core/` | 27 case files (13 domain cases with 242 checkpoints, 14 core trading cases) with synthetic users and balances. They were written to drive OPEX. |
| `evidence/` | The recorded OPEX trace for each case. |
| `docs/EVIDENCE.md` | The equivalence results of release 26.12. |
| `scripts/test.sh` | Builds every domain and replays the cases. |

## Equivalence evidence

Release 26.12 was checked against OPEX at the pinned commit `c246a3cf`. 373 of 401 REST endpoints (93.0%) were replayed directly. The full regression had 2,783 checkpoints: 2,728 exact, 55 classified (each with a named reason) and 0 unexplained differences. The 28 REST endpoints that are not translated forward to services that are not in the pinned OPEX source. See [docs/EVIDENCE.md](docs/EVIDENCE.md).

This repository replays 27 of the cases of that run: 13 domain cases and 14 core trading cases. The rest of the run needs the OPEX source, PostgreSQL, Redis or S++ Enterprise.

## Build and test on S++ Community

You need JDK 25, Maven and Python 3. You also need the Community CLI from [spp-basic](https://github.com/lidonge/spp-basic) (`main`).

```bash
git clone https://github.com/lidonge/spp-basic.git
(cd spp-basic && mvn -B -q -Pbasic -pl :spp-basic-cli -am install -DskipTests)
export JAVA_HOME=/path/to/jdk-25
export BASIC_CLI_JAR=$PWD/spp-basic/sdk-tools/basic-cli/target/spp-basic-cli-1.0-SNAPSHOT.jar
scripts/test.sh                 # all domains and all cases
scripts/test.sh s29-api-history # one case
SPP_BASIC_DIR=$PWD/spp-basic scripts/test-core.sh   # the 14 core trading cases
```

For each domain, the script runs `check`, generates Java, compiles it, and compiles the driver. For each case, it replays the commands and compares replies and state with the recorded OPEX trace. A case passes when every checkpoint matches. `scripts/test-core.sh` replays the core trading cases with the runtime test of spp-basic and compares the result with the recorded OPEX traces. One of the 14 is a recorded departure: OPEX records a rejected fill-or-kill order as an order row, S++ does not. The domains that have no recorded trace here (`trading`, `walletstats`, `apiswapcount`) are checked, generated and compiled only. CI does the same (`.github/workflows/ci.yml`).

## S++ size

Counted with `scripts/loc.py`, which counts code lines only, so layout does not change the number. APP and PHY files are not counted.

| Part | Declarations | Logic | Total |
| --- | ---: | ---: | ---: |
| Trading core (`spp/trading`) | 95 | 226 | 321 |
| All other domains (ten domains) | 406 | 169 | 575 |
| Whole repository | 501 | 395 | 896 |

## Not in this repository

Distributed deployment, QService (the hot conserved-value store and matching service) and the high-performance options are part of S++ Enterprise. See [servpp.com](https://servpp.com). The S++ business rules are the same in every mode. This repository only ships the single-process Community build.

## Licence

Apache-2.0, see `LICENSE`. S++ Exchange reproduces the behaviour of OPEX, which is MIT-licensed, Copyright (c) 2021 OPEX. The notice and the licence text are in `NOTICE`. Other components are listed in `NOTICE-third-party.md`. No OPEX source code is copied.
