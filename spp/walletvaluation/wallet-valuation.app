domain walletvaluation;
tables entities {
    table VALUATION_OWNERS(ValuationOwner) { primarykey(ValuationOwner.owner); }
    table VALUATION_WALLETS(ValuationWallet) { primarykey(ValuationWallet.registrationOrder); }
    table VALUATION_BIDS(ValuationBid) { primarykey(ValuationBid.pair); }
}
scope { local {
    query valuationTotal using mybatis "mappers/wallet-valuation.xml#sumWalletValuation" sumWalletValuation;
    query unpricedAssets using mybatis "mappers/wallet-valuation.xml#findUnpricedAssets" findUnpricedAssets;
} }
