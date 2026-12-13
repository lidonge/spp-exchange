domain walletinquiry;
tables entities {
    table INQUIRY_OWNERS(InquiryOwner) { primarykey(InquiryOwner.uuid); }
    table INQUIRY_ASSETS(InquiryAsset) { primarykey(InquiryAsset.code); }
    table INQUIRY_WALLETS(InquiryWallet) { primarykey(InquiryWallet.account); }
    table WITHDRAW_LIMITS(WithdrawLimit) { primarykey(WithdrawLimit.limitKey); }
    table WALLET_LEDGER(LedgerEntry) { primarykey(LedgerEntry.reference); }
}
scope { local {
    query evidence using mybatis "mappers/wallet-limits.xml#walletLimitEvidence" walletLimitEvidence;
    query evidences using mybatis "mappers/wallet-limits.xml#ownerLimitEvidence" ownerLimitEvidence;
} }
