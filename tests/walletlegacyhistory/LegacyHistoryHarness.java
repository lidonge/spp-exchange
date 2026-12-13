import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.generated.walletlegacyhistory.model.LegacyDeposit;
import com.servpp.generated.walletlegacyhistory.model.LegacyHistoryFilter;
import com.servpp.generated.walletlegacyhistory.model.LegacyTransfer;
import com.servpp.generated.walletlegacyhistory.model.ReadLegacyDepositsRequest;
import com.servpp.generated.walletlegacyhistory.model.ReadLegacyTransactionsRequest;
import com.servpp.service.Service;
import com.servpp.service.jdbc.DriverManagerJdbcDataSource;
import com.servpp.service.runtime.LocalGeneratedServiceRuntime;
import com.servpp.service.server.DefaultServiceContainer;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class LegacyHistoryHarness {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String PACKAGE = "com.servpp.generated.walletlegacyhistory.service.";

    public static void main(String[] args) throws Exception {
        JsonNode fixture = MAPPER.readTree(Path.of(args[0]).toFile());
        var dataSource = new DriverManagerJdbcDataSource("org.h2.Driver", "jdbc:h2:mem:walletlegacyhistory;DB_CLOSE_DELAY=-1", null, null);
        var runtime = LocalGeneratedServiceRuntime.jsonSnapshots(dataSource, MAPPER, ignored -> null);
        Path resources = Path.of(args[2]).resolve("META-INF/spp");
        try (var catalog = Files.newInputStream(resources.resolve("app-ddl.properties"))) {
            runtime.loadAppDdlCatalog(catalog);
        }
        try (var physical = Files.newInputStream(resources.resolve("physical.properties"))) {
            runtime.loadPhysicalRuntimeCatalog(physical);
        }
        var services = DefaultServiceContainer.getInstance();
        try (var classes = Files.list(Path.of(args[3]).resolve(PACKAGE.replace('.', '/')))) {
            for (Path path : classes.sorted(Comparator.comparing(path -> path.getFileName().toString().startsWith("SimpleRead"))).toList()) {
                String name = path.getFileName().toString();
                if (name.startsWith("Simple") && name.endsWith(".class") && !name.contains("$")) {
                    var service = Class.forName(PACKAGE + name.substring(0, name.length() - 6));
                    runtime.getGeneratedServiceRuntime().register(services, (Service) service.getConstructor().newInstance());
                }
            }
        }
        try (var connection = dataSource.getConnection()) {
            seed(connection, fixture.get("configuration").get("tables"));
        }
        try (var writer = Files.newBufferedWriter(Path.of(args[1]))) {
            for (JsonNode checkpoint : fixture.get("checkpoints")) {
                var action = checkpoint.get("action");
                var filter = bind(action);
                Object reply = switch (action.get("method").asText()) {
                    case "walletLegacyDeposits" -> deposits(runtime, filter);
                    case "walletLegacyTransactions" -> transactions(runtime, filter);
                    default -> throw new IllegalArgumentException(action.toString());
                };
                writer.write(MAPPER.writeValueAsString(Map.of("id", checkpoint.get("id").asText(), "result", "DONE", "reply", reply)));
                writer.newLine();
            }
        }
    }

    private static LegacyHistoryFilter bind(JsonNode action) {
        var filter = new LegacyHistoryFilter();
        filter.setHolder(action.get("user").asText());
        filter.setCurrency(action.path("coin").asText(null));
        filter.setCategory(action.path("category").asText(null));
        filter.setFromTime(time(action.path("startTime").asText(null)));
        filter.setThroughTime(time(action.path("endTime").asText(null)));
        filter.setLimit(BigDecimal.valueOf(action.path("limit").asInt(10)));
        filter.setOffset(BigDecimal.valueOf(action.path("offset").asInt(0)));
        filter.setAscending(action.path("ascendingByTime").asBoolean(false));
        return filter;
    }

    private static List<Map<String, Object>> deposits(LocalGeneratedServiceRuntime runtime, LegacyHistoryFilter filter) {
        var request = new ReadLegacyDepositsRequest();
        request.setLegacyHistoryFilter(filter);
        request.setLegacyDeposits(new ArrayList<>());
        runtime.executeGeneratedService("readLegacyDeposits", request);
        return request.getLegacyDeposits().stream().sorted(Comparator.comparing(LegacyDeposit::getTransferNumber)).map(row -> {
            var reply = common(row.getTransferNumber(), row.getCurrency(), row.getAmount(), row.getDescription(), row.getReference(), row.getPostedAt(), row.getCategory());
            reply.put("wallet", row.getWalletType());
            return reply;
        }).toList();
    }

    private static List<Map<String, Object>> transactions(LocalGeneratedServiceRuntime runtime, LegacyHistoryFilter filter) {
        var request = new ReadLegacyTransactionsRequest();
        request.setLegacyHistoryFilter(filter);
        request.setLegacyTransfers(new ArrayList<>());
        runtime.executeGeneratedService("readLegacyTransactions", request);
        var rows = request.getLegacyTransfers().stream();
        if (Boolean.TRUE.equals(filter.getAscending())) rows = rows.sorted(Comparator.comparing(LegacyTransfer::getTransferNumber));
        return rows.map(row -> {
            var reply = common(row.getTransferNumber(), row.getCurrency(), row.getAmount(), row.getDescription(), row.getReference(), row.getPostedAt(), row.getCategory());
            reply.put("srcWalletType", row.getSourceType());
            reply.put("destWalletType", row.getDestinationType());
            reply.put("senderUuid", row.getSender());
            reply.put("receiverUuid", row.getReceiver());
            reply.put("withdraw", row.getWithdrawal());
            return reply;
        }).toList();
    }

    private static Map<String, Object> common(BigDecimal number, String currency, BigDecimal amount, String description,
                                               String reference, BigDecimal postedAt, String category) {
        var row = new LinkedHashMap<String, Object>();
        row.put("id", number);
        row.put("currency", currency);
        row.put("amount", amount);
        row.put("description", description);
        row.put("ref", reference);
        row.put("date", postedAt);
        row.put("category", category);
        return row;
    }

    private static void seed(Connection connection, JsonNode tables) throws SQLException {
        var owners = new ArrayList<String>();
        tables.get("wallet_owner").forEach(owner -> owners.add(owner.get("uuid").asText()));
        int walletNumber = 0;
        for (JsonNode wallet : tables.get("wallet")) {
            insert(connection, "insert into LEDGER_WALLETS (walletNumber, holder, currency, walletType) values (?, ?, ?, ?)",
                    ++walletNumber, owners.get(wallet.get("owner").asInt() - 1), wallet.get("currency").asText(), wallet.get("wallet_type").asText());
        }
        int transferNumber = 0;
        for (JsonNode transfer : tables.get("transaction")) {
            insert(connection, "insert into LEDGER_TRANSFERS (transferNumber, sourceWallet, destinationWallet, amount, description, reference, postedAt, category) values (?, ?, ?, ?, ?, ?, ?, ?)",
                    ++transferNumber, transfer.get("source_wallet").asInt(), transfer.get("dest_wallet").asInt(),
                    new BigDecimal(transfer.get("dest_amount").asText()), transfer.path("description").asText(null), transfer.path("transfer_ref").asText(null),
                    time(transfer.get("transaction_date").asText().replace(' ', 'T')), transfer.get("transfer_category").asText());
        }
    }

    private static BigDecimal time(String value) {
        return value == null ? null : BigDecimal.valueOf(LocalDateTime.parse(value).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli());
    }

    private static void insert(Connection connection, String sql, Object... values) throws SQLException {
        try (var statement = connection.prepareStatement(sql)) {
            for (int index = 0; index < values.length; index++) statement.setObject(index + 1, values[index]);
            statement.executeUpdate();
        }
    }
}
