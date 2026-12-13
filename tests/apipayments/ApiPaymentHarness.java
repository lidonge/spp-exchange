import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.generated.apipayments.model.PaymentHistoryFilter;
import com.servpp.generated.apipayments.model.PaymentHistoryRecord;
import com.servpp.generated.apipayments.model.PaymentStatus;
import com.servpp.generated.apipayments.model.ReadApiPaymentsRequest;
import com.servpp.generated.apipayments.service.SimpleFindApiPayments;
import com.servpp.generated.apipayments.service.SimpleReadApiPayments;
import com.servpp.service.jdbc.DriverManagerJdbcDataSource;
import com.servpp.service.runtime.LocalGeneratedServiceRuntime;
import com.servpp.service.server.DefaultServiceContainer;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

public final class ApiPaymentHarness {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    public static void main(String[] args) throws Exception {
        var fixture = MAPPER.readTree(Path.of(args[0]).toFile());
        var source = new DriverManagerJdbcDataSource("org.h2.Driver", "jdbc:h2:mem:apipayments;DB_CLOSE_DELAY=-1", null, null);
        var runtime = LocalGeneratedServiceRuntime.jsonSnapshots(source, MAPPER, ignored -> null);
        var resources = Path.of(args[2]).resolve("META-INF/spp");
        try (var catalog = Files.newInputStream(resources.resolve("app-ddl.properties"))) {
            runtime.loadAppDdlCatalog(catalog);
        }
        try (var physical = Files.newInputStream(resources.resolve("physical.properties"))) {
            runtime.loadPhysicalRuntimeCatalog(physical);
        }
        var services = DefaultServiceContainer.getInstance();
        var generated = runtime.getGeneratedServiceRuntime();
        generated.register(services, new SimpleFindApiPayments());
        generated.register(services, new SimpleReadApiPayments());
        try (var connection = source.getConnection()) {
            seed(connection, fixture.path("configuration").path("tables"));
        }
        try (var writer = Files.newBufferedWriter(Path.of(args[1]))) {
            for (var checkpoint : fixture.get("checkpoints")) {
                var input = checkpoint.get("action");
                String route = text(input, "method");
                boolean admin = route.startsWith("apiAdmin");
                boolean deposit = route.endsWith("Deposits") || route.equals("apiFullDepositHistory");
                var filter = bind(input, admin, deposit);
                var request = new ReadApiPaymentsRequest();
                request.setPaymentHistoryFilter(filter);
                request.setPaymentHistoryRecords(new ArrayList<>());
                var statuses = new ArrayList<PaymentStatus>();
                JsonNode status = input.get("status");
                if (status != null && status.isArray()) status.forEach(value -> statuses.add(status(value.asText())));
                else if (status != null && !status.isNull()) statuses.add(status(status.asText()));
                request.setPaymentStatuses(statuses);
                runtime.executeGeneratedService("readApiPayments", request);
                var rows = request.getPaymentHistoryRecords().stream().map(payment -> response(payment, admin, deposit)).toList();
                writer.write(MAPPER.writeValueAsString(Map.of("id", checkpoint.path("id").asText(), "result", "DONE", "reply", rows)));
                writer.newLine();
            }
        }
    }

    private static PaymentHistoryFilter bind(JsonNode input, boolean admin, boolean deposit) {
        var filter = new PaymentHistoryFilter();
        filter.setAdminSearch(admin);
        filter.setPaymentKind(deposit ? "DEPOSIT" : "WITHDRAW");
        filter.setHolder(text(input, admin ? "uuid" : "user"));
        filter.setCurrency(text(input, "currency"));
        filter.setReference(text(input, "withdrawUuid"));
        filter.setAddress(text(input, deposit ? "sourceAddress" : "destAddress"));
        filter.setTransactionReference(text(input, deposit ? "transactionRef" : "destTxRef"));
        filter.setAscending(input.path("ascendingByTime").asBoolean());
        filter.setStartTime(time(text(input, "startTime")));
        filter.setEndTime(time(text(input, "endTime")));
        filter.setLimit(BigDecimal.valueOf(input.path("limit").asInt(10)));
        filter.setOffset(BigDecimal.valueOf(input.path("offset").asInt(0)));
        return filter;
    }

    private static PaymentStatus status(String value) {
        var status = new PaymentStatus();
        status.setCode(value);
        return status;
    }

    private static Map<String, Object> response(PaymentHistoryRecord payment, boolean admin, boolean deposit) {
        var row = new LinkedHashMap<String, Object>();
        row.put(deposit ? "id" : "withdrawId", payment.getPaymentReference());
        row.put("uuid", payment.getHolder());
        if (admin) row.put("ownerName", payment.getOwnerName());
        row.put("currency", payment.getCurrency());
        row.put("amount", apiDecimal(payment.getAmount()));
        row.put("status", payment.getStatus());
        row.put("attachment", payment.getAttachment());
        row.put("createDate", payment.getCreatedAt());
        row.put("transferMethod", payment.getTransferMethod());
        if (deposit) {
            row.put("network", payment.getNetwork());
            row.put("note", payment.getNote());
            row.put("transactionRef", payment.getTransactionReference());
            row.put("sourceAddress", payment.getAddress());
            row.put("type", payment.getPaymentType());
        } else {
            row.put("appliedFee", apiDecimal(payment.getAppliedFee()));
            row.put("destAmount", apiDecimal(payment.getDestAmount()));
            row.put("destSymbol", payment.getDestSymbol());
            row.put("destAddress", payment.getAddress());
            row.put("destNetwork", payment.getNetwork());
            row.put("destNote", payment.getNote());
            row.put("destTransactionRef", payment.getTransactionReference());
            row.put("statusReason", payment.getStatusReason());
            row.put("applicator", payment.getApplicator());
            row.put("withdrawType", payment.getPaymentType());
            row.put("lastUpdateDate", payment.getUpdatedAt());
            row.put("otpRequired", payment.getOtpRequired());
        }
        return row;
    }

    private static void seed(Connection connection, JsonNode tables) throws Exception {
        var names = new HashMap<String, String>();
        for (var owner : tables.path("wallet_owner")) {
            String[] title = owner.path("title").asText().split("\\|", -1);
            names.put(owner.path("uuid").asText(), title.length > 1 ? title[1] : "");
        }
        try (var insert = connection.prepareStatement("""
                insert into API_PAYMENT_HISTORY (paymentReference, holder, ownerName, paymentKind, currency, amount, appliedFee,
                  destAmount, destSymbol, address, network, note, transactionReference, statusReason, status, applicator, paymentType,
                  attachment, createdAt, updatedAt, transferMethod, otpRequired) values (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                """)) {
            for (boolean deposit : new boolean[]{true, false}) {
                for (var row : tables.path(deposit ? "deposits" : "withdraws")) {
                    String holder = text(row, "uuid");
                    Object[] values = {text(row, deposit ? "deposit_uuid" : "withdraw_uuid"), holder, names.get(holder), deposit ? "DEPOSIT" : "WITHDRAW",
                            text(row, "currency"), decimal(row, "amount"), decimal(row, "applied_fee"), decimal(row, "dest_amount"), text(row, "dest_symbol"),
                            text(row, deposit ? "source_address" : "dest_address"), text(row, deposit ? "network" : "dest_network"),
                            text(row, deposit ? "note" : "dest_notes"), text(row, deposit ? "transaction_ref" : "dest_transaction_ref"), text(row, "status_reason"),
                            text(row, "status"), text(row, "applicator"), text(row, deposit ? "deposit_type" : "withdraw_type"), text(row, "attachment"),
                            time(text(row, "create_date")), time(text(row, "last_update_date")), text(row, "transfer_method"),
                            row.has("otp_required") ? decimal(row, "otp_required") : BigDecimal.ZERO};
                    for (int i = 0; i < values.length; i++) insert.setObject(i + 1, values[i]);
                    insert.addBatch();
                }
            }
            insert.executeBatch();
        }
    }

    private static String text(JsonNode node, String field) { return node.path(field).asText(null); }
    private static BigDecimal decimal(JsonNode node, String field) {
        String value = text(node, field);
        return value == null ? null : new BigDecimal(value);
    }
    private static BigDecimal time(String date) {
        return date == null ? null : BigDecimal.valueOf(LocalDateTime.parse(date.replace(' ', 'T')).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli());
    }
    private static BigDecimal apiDecimal(BigDecimal value) {
        if (value == null) return null;
        BigDecimal plain = value.stripTrailingZeros();
        return plain.scale() > 0 ? BigDecimal.valueOf(plain.doubleValue()) : plain;
    }
}
