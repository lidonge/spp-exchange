domain walletlegacyhistory;
tables entities {
    table LEDGER_WALLETS(LedgerWallet) { primarykey(LedgerWallet.walletNumber); }
    table LEDGER_TRANSFERS(LedgerTransfer) { primarykey(LedgerTransfer.transferNumber); }
}
scope { local {
    query legacyDeposits using mybatis "mappers/legacy-history.xml#findLegacyDeposits" findLegacyDeposits;
    query legacyTransfers using mybatis "mappers/legacy-history.xml#findLegacyTransfers" findLegacyTransfers;
} }
