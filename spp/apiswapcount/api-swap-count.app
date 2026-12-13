domain apiswapcount;
tables entities {
    table API_SWAP_RESERVATIONS(SwapReservation) { primarykey(SwapReservation.reference); }
}
scope { local {
    query swapCount using mybatis "mappers/api-swap-count.xml#countSwapReservations" countSwapReservations;
} }
