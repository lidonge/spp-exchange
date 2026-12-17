domain opex;
nullable OrderRequest.quantity, OrderRequest.price, OrderRequest.budget;

application opexApp {
    environment develop {
        deploy opex;
        transactions {
            mode: LOCAL;
            resource: orderPool;
        }
    }
}
transactions { default at resource orderPool; }
pushdown matchOrder to orderPool;
pushdown refundResting to orderPool;
technical services { orderSequenceEngine; }
serial orderSequence using orderSequenceEngine {}

tables entities {
    table MARKETS(Market) {
        primarykey(Market.symbol);
        foreignkey(Market.feeQuote) references Position;
        foreignkey(Market.feeBase) references Position;
    }
    table ASSETS(Asset) { primarykey(Asset.code); }
    table CONTRACTS(TraderContract) { primarykey(TraderContract.trader); }
    table POSITIONS(Position) { primarykey(Position.account); }
    table GATEWAYS(Gateway) { primarykey(Gateway.asset); }
    table BOOK_ORDERS(BookOrder) {
        primarykey(BookOrder.market, BookOrder.seq);
        index bookPrice(BookOrder.market, BookOrder.side, BookOrder.live, BookOrder.price);
        unique index bookOrderId(BookOrder.market, BookOrder.orderId);
        foreignkey(BookOrder.pay) references Position;
        foreignkey(BookOrder.receive) references Position;
        auto BookOrder.seq serial orderSequence;
    }
}
quantumStore values { attribute Position.balance; attribute BookOrder.held; attribute Gateway.balance; }

scope {
    local {
        repository market where (symbol == request.symbol) using orderPool for update optional findMarket;
        repository market where (symbol == request.symbol) using orderPool optional findOrderMarket;
        findStoredMarket;
        repository book where (symbol == request.symbol) using orderPool for update optional lockOrderBook;
        findStoredPosition;
        repository pay where (account == request.payAccount) using orderPool optional findPayPosition;
        repository receive where (account == request.receiveAccount) using orderPool optional findReceivePosition;
        repository contract where (trader == request.trader) using orderPool optional findTraderContract;
        repository feeBase where (account == market.feeBase.account) using orderPool findFeeBase;
        repository feeQuote where (account == market.feeQuote.account) using orderPool findFeeQuote;
        findBookOrder;
        repository makers where (market == plan.market and side == plan.makerSide and live == plan.live and price <= plan.bound)
            first 256 using orderPool for update findAsks;
        repository makers where (market == plan.market and side == plan.makerSide and live == plan.live and price >= plan.bound)
            first 256 descending using orderPool for update findBids;
        repository rest where (market == request.symbol and orderId == request.orderId)
            using orderPool for update optional findResting;
        persist makers update keys (market, seq) updateOrders;
        persist rest update keys (market, seq) updateResting;
        persist placed insert keys (market, seq) number(placed.orderId, "OX") insertOrders;
        quantum resource(orderPool, Position.balance, BookOrder.held) matchOrder;
        quantum resource(orderPool, Position.balance, BookOrder.held) refundResting;
        repository asset where (code == funds.asset) using orderPool optional findAsset;
        repository position where (account == funds.account) using orderPool optional findPosition;
        repository gateway where (asset == funds.asset) using orderPool findGateway;
        quantum resource(tradingUnits, Gateway.balance, Position.balance) creditDeposit;
        quantum resource(tradingUnits, Position.balance, Gateway.balance) debitWithdrawal;
    }
}
