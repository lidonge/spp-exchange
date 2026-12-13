domain wallethistory;
tables entities {
    table HISTORY_ASSETS(HistoryAsset) { primarykey(HistoryAsset.code); }
    table STAT_WALLETS(StatWallet) { primarykey(StatWallet.walletKey); }
    table USER_TRANSACTIONS(UserTransaction) { primarykey(UserTransaction.entryNumber); }
    table PAYMENT_ENTRIES(PaymentEntry) { primarykey(PaymentEntry.reference); }
    table SWAP_ENTRIES(SwapEntry) { primarykey(SwapEntry.reserveNumber); }
    table TRADE_ENTRIES(TradeEntry) { primarykey(TradeEntry.transferNumber); }
}
scope { local {
    query historyRows using mybatis "mappers/wallet-history.xml#userTransactionRows" userTransactionRows;
    query historyCount using mybatis "mappers/wallet-history.xml#userTransactionCount" userTransactionCount;
    query summaryRows using mybatis "mappers/wallet-history.xml#tradeSummaryRows" tradeSummaryRows;
    query summaryRows using mybatis "mappers/wallet-history.xml#depositSummaryRows" depositSummaryRows;
    query summaryRows using mybatis "mappers/wallet-history.xml#withdrawSummaryRows" withdrawSummaryRows;
    query paymentRows using mybatis "mappers/wallet-history.xml#depositHistoryRows" depositHistoryRows;
    query historyCount using mybatis "mappers/wallet-history.xml#depositHistoryCount" depositHistoryCount;
    query paymentRows using mybatis "mappers/wallet-history.xml#withdrawHistoryRows" withdrawHistoryRows;
    query historyCount using mybatis "mappers/wallet-history.xml#withdrawHistoryCount" withdrawHistoryCount;
    query statWalletRows using mybatis "mappers/wallet-history.xml#walletDataRows" walletDataRows;
    query statGroupRows using mybatis "mappers/wallet-history.xml#walletGroupRows" walletGroupRows;
    query statTotalRows using mybatis "mappers/wallet-history.xml#systemTotalRows" systemTotalRows;
    query statTotalRows using mybatis "mappers/wallet-history.xml#userTotalRows" userTotalRows;
    query statCount using mybatis "mappers/wallet-history.xml#currencyTotal" currencyTotal;
    query adminPaymentRows using mybatis "mappers/wallet-history.xml#adminDepositRows" adminDepositRows;
    query adminPaymentRows using mybatis "mappers/wallet-history.xml#adminWithdrawRows" adminWithdrawRows;
    query swapEntries using mybatis "mappers/wallet-history.xml#adminSwapRows" adminSwapRows;
    query adminTradeRows using mybatis "mappers/wallet-history.xml#tradeHistoryRows" tradeHistoryRows;
} }
