domain walletwithdraw;
tables entities {
    table WITHDRAWALS(Withdrawal) { primarykey(Withdrawal.withdrawReference); }
}
scope { local {
    query withdrawals using mybatis "mappers/wallet-withdraw.xml#lookupWithdrawal" lookupWithdrawal;
} }
