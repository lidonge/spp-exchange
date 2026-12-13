# Equivalence evidence (release 26.12)

These figures are copied from the 26.12 release note of the OPEX-to-S++ translation. They describe the full regression run of that
release against the pinned OPEX (commit `c246a3cf6d1662a2e6048fc7a247add3a91c767e`, MIT licence, copyright 2021 OPEX). The original side was
run in-process on PostgreSQL 16. No new claim is made here.

This repository carries the Community-runnable part of that evidence: 13 of the cases, 242 checkpoints, with the recorded OPEX trace
next to each case (`cases/`, `evidence/`). `scripts/test.sh` replays them on S++ Community and compares them with the recorded OPEX trace. The other suites of the
release run need the OPEX source, PostgreSQL, Redis or S++ Enterprise, and are not part of this repository.

## Coverage (directly verified)

Figures from the release coverage inventory, counting only endpoints/handlers replayed directly against the pinned original:

- REST endpoints: 373 of 401 = 93.0%.
- All (REST + Kafka handlers + jobs): 396 of 424 = 93.4%.

Only these two figures are claimed. The 28 remaining REST rows are listed below.

## Regression result of the release run

Every suite in the inventory was re-run on the release tree: 82 comparer runs (81 inventory rows; the wallet snapshot row is two runs).
Grand total: **2783 checkpoints, 2728 exact, 55 classified, 0 differ**, equal to the inventory totals (2783 / 2728 / 55 / 0).
The per-row figures also equal the inventory rows one for one.

Definitions: *exact* = both sides agree (including source quirks that S++ reproduces on purpose); *classified* = S++ differs from the
pinned original on purpose, each with a named code (original crashes, loses information or has a declared precision limit); *differ* = unexplained
(none).

Note on `s15-market-rest` (146 checkpoints): the comparer prints `match, classified TAG` for 53 rows, but 52 of them are rows where original and S++ agree
(reproduced quirks MOST_VOLUME/MOST_TRADES_ORDER_ASC, STATS_CACHE_IGNORES_LIMIT, TX_HISTORY_TIE_ORDER_UNSTABLE, SOURCE_EXCEPTION_AS_BUSINESS_ERROR). Only
`order-nostatus` (ORDER_BY_OUID_NPE_WITHOUT_STATUS: the original throws a NullPointerException) is a departure. So the row is 145 exact + 1 classified, not 93 + 53.

Not run: the full-stack Docker Compose comparison (S13) was not part of this run; it needs the downstream services below and remains open.
No suite of the 82 failed or was skipped.

## Regression table of the release run

| suite | checkpoints | exact | classified | differ |
|---|---:|---:|---:|---:|
| core-all | 32 | 29 | 3 | 0 |
| ppa-admin | 68 | 68 | 0 | 0 |
| ppa-pf2 | 265 | 261 | 4 | 0 |
| ppa-pf2api | 172 | 169 | 3 | 0 |
| ppa-price | 74 | 74 | 0 | 0 |
| ppa-price2 | 53 | 53 | 0 | 0 |
| ppa-priceapi | 30 | 28 | 2 | 0 |
| ppa-profile-events | 13 | 13 | 0 | 0 |
| ppa-profile | 73 | 73 | 0 | 0 |
| ppa-profileapi | 52 | 52 | 0 | 0 |
| s10-prices | 8 | 8 | 0 | 0 |
| s11-profile-risk | 9 | 9 | 0 | 0 |
| s12-chain-gateway | 12 | 12 | 0 | 0 |
| s14-bcgw-admin | 92 | 82 | 10 | 0 |
| s14-wallet-otc-rates | 56 | 56 | 0 | 0 |
| s15-market-rest | 146 | 145 | 1 | 0 |
| s15-pair-setting | 29 | 25 | 4 | 0 |
| s15-wallet-swap | 44 | 44 | 0 | 0 |
| s16-accountant-config | 88 | 88 | 0 | 0 |
| s16-wallet-manual-funds | 29 | 29 | 0 | 0 |
| s17-wallet-reads | 33 | 33 | 0 | 0 |
| s18-wallet-voucher-reads | 31 | 31 | 0 | 0 |
| s19-wallet-terminals-localization | 80 | 80 | 0 | 0 |
| s20-wallet-consumers | 26 | 24 | 2 | 0 |
| s21-wallet-withdraw-limits | 20 | 20 | 0 | 0 |
| s22-wallet-swap-transitive | 15 | 15 | 0 | 0 |
| s23-wallet-history-summary | 83 | 83 | 0 | 0 |
| s24-wallet-admin-leftovers | 37 | 31 | 6 | 0 |
| s25-api-otc | 86 | 86 | 0 | 0 |
| s26-api-otc-price | 50 | 50 | 0 | 0 |
| s27-api-pair | 18 | 16 | 2 | 0 |
| s27-wallet-snapshot-nocurrency | 7 | 7 | 0 | 0 |
| s27-wallet-snapshot | 64 | 59 | 5 | 0 |
| s28-api-onchain-loc | 22 | 18 | 4 | 0 |
| s28-api-orders | 38 | 38 | 0 | 0 |
| s28-api-terminals | 69 | 69 | 0 | 0 |
| s29-api-history | 90 | 90 | 0 | 0 |
| s29-api-swap | 33 | 33 | 0 | 0 |
| s30-api-user-swaps | 44 | 44 | 0 | 0 |
| s31-api-wallet-asset | 19 | 19 | 0 | 0 |
| s32-api-admin-wallet | 13 | 13 | 0 | 0 |
| s33-binance-wallet-asset | 16 | 16 | 0 | 0 |
| s34-api-wallet-deposit-address | 15 | 15 | 0 | 0 |
| s35-api-wallet-limits | 4 | 4 | 0 | 0 |
| s36-binance-wallet-estimated-value | 9 | 9 | 0 | 0 |
| s37-wallet-currency-configuration | 19 | 19 | 0 | 0 |
| s38-wallet-legacy-transaction-history | 16 | 16 | 0 | 0 |
| s39-wallet-admin-transactions | 10 | 10 | 0 | 0 |
| s40-wallet-otc-price | 46 | 46 | 0 | 0 |
| s41-wallet-withdraw-detail | 10 | 10 | 0 | 0 |
| s42-accountant-events | 10 | 10 | 0 | 0 |
| s43-accountant-currency-price-job | 6 | 6 | 0 | 0 |
| s44-market-order-report | 3 | 3 | 0 | 0 |
| s45-api-withdraw-detail | 5 | 5 | 0 | 0 |
| s46-api-payment-history-counts | 7 | 7 | 0 | 0 |
| s47-api-market-admin-history | 12 | 12 | 0 | 0 |
| s48-api-user-activity | 4 | 4 | 0 | 0 |
| s49-binance-account | 5 | 5 | 0 | 0 |
| s50-api-users-detail-assets | 6 | 6 | 0 | 0 |
| s51-api-payment-history | 18 | 18 | 0 | 0 |
| s52-api-user-swap-count | 7 | 7 | 0 | 0 |
| s53-api-provider-prices | 9 | 9 | 0 | 0 |
| s54-binance-landing-reads | 6 | 6 | 0 | 0 |
| s55-api-manual-funds | 29 | 29 | 0 | 0 |
| s56-api-otc-sparkline | 5 | 5 | 0 | 0 |
| s57-api-gateways | 10 | 9 | 1 | 0 |
| s58-api-deposit-webhook | 8 | 8 | 0 | 0 |
| s6-fake-custody | 12 | 12 | 0 | 0 |
| s7-voucher | 21 | 21 | 0 | 0 |
| s7-wallet-configuration | 34 | 34 | 0 | 0 |
| s7-wallet-postings | 22 | 22 | 0 | 0 |
| s7-wallet-transfer | 17 | 17 | 0 | 0 |
| s7-withdrawal-activation | 6 | 6 | 0 | 0 |
| s7-withdrawal-approval | 9 | 9 | 0 | 0 |
| s7-withdrawal-limit | 8 | 8 | 0 | 0 |
| s8-accountant-activity | 20 | 17 | 3 | 0 |
| s8-fee-configuration | 11 | 10 | 1 | 0 |
| s9-binance-orders | 40 | 40 | 0 | 0 |
| s9-live-candles | 7 | 7 | 0 | 0 |
| s9-live-order-reads | 26 | 22 | 4 | 0 |
| s9-public-klines | 8 | 8 | 0 | 0 |
| s9-public-market | 24 | 24 | 0 | 0 |
| **total (82 suites)** | **2783** | **2728** | **55** | **0** |

## Not translated, and why

28 REST rows (all in the api module: 15 config/CMS/user-level rows, 11 support rows, 1 support attachment row, plus the landing external-rate row; see the
`not translated` rows of the release coverage inventory, each with file:line evidence) are not translated. The handlers are live in the pinned api module and each has
a thin proxy implementation, but the downstream service they forward to is not part of the pinned source (`opex-config`, `opex-support`, `opex-storage`, and the
market route `/v1/rate/{base}/EXTERNAL`). With no backend there is no behaviour to translate or replay. Rows are not counted as "not in pinned source" because the
route itself exists in the pinned api.
Also open: the Spring request-binding failures (HTTP 400 before the controller runs) are not replayable in process; see the inventory notes.
