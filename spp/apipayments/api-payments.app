domain apipayments;
tables entities {
    table API_PAYMENT_HISTORY(PaymentHistoryRecord) {
        primarykey(PaymentHistoryRecord.paymentKind, PaymentHistoryRecord.paymentReference);
    }
}
scope { local {
    query paymentHistoryRecords using mybatis "mappers/api-payments.xml#findApiPayments" findApiPayments;
} }
