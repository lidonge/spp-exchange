import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.servpp.generated.walletwithdraw.model.ReadWithdrawalRequest;
import com.servpp.generated.walletwithdraw.model.WithdrawalLookup;
import com.servpp.generated.walletwithdraw.service.SimpleLookupWithdrawal;
import com.servpp.generated.walletwithdraw.service.SimpleReadWithdrawal;
import com.servpp.service.jdbc.DriverManagerJdbcDataSource;
import com.servpp.service.runtime.LocalGeneratedServiceRuntime;
import com.servpp.service.server.DefaultServiceContainer;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;

public final class WalletWithdrawHarness {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    public static void main(String[] args) throws Exception {
        JsonNode fixture = MAPPER.readTree(Path.of(args[0]).toFile());
        var source = new DriverManagerJdbcDataSource("org.h2.Driver", "jdbc:h2:mem:walletwithdraw;DB_CLOSE_DELAY=-1", null, null);
        var runtime = LocalGeneratedServiceRuntime.jsonSnapshots(source, MAPPER, ignored -> null);
        Path resources = Path.of(args[2]).resolve("META-INF/spp");
        try (var catalog = Files.newInputStream(resources.resolve("app-ddl.properties"))) {
            runtime.loadAppDdlCatalog(catalog);
        }
        try (var physical = Files.newInputStream(resources.resolve("physical.properties"))) {
            runtime.loadPhysicalRuntimeCatalog(physical);
        }
        var services = DefaultServiceContainer.getInstance();
        var generated = runtime.getGeneratedServiceRuntime();
        generated.register(services, new SimpleLookupWithdrawal());
        generated.register(services, new SimpleReadWithdrawal());

        try (var connection = source.getConnection()) {
            for (JsonNode withdrawal : fixture.path("configuration").path("tables").path("withdraws")) {
                seed(connection, withdrawal);
            }
        }
        try (var writer = Files.newBufferedWriter(Path.of(args[1]))) {
            for (JsonNode checkpoint : fixture.get("checkpoints")) {
                var lookup = new WithdrawalLookup();
                lookup.setReference(checkpoint.path("action").path("reference").asText());
                var request = new ReadWithdrawalRequest();
                request.setWithdrawalLookup(lookup);
                request.setWithdrawals(new ArrayList<>());
                runtime.executeGeneratedService("readWithdrawal", request);
                var row = new LinkedHashMap<String, Object>();
                row.put("id", checkpoint.get("id").asText());
                boolean found = !request.getWithdrawals().isEmpty();
                row.put("result", found ? "DONE" : "HTTP 404");
                if (found) {
                    ObjectNode response = MAPPER.valueToTree(request.getWithdrawals().getFirst());
                    response.set("withdrawId", response.remove("withdrawReference"));
                    response.set("uuid", response.remove("holder"));
                    row.put("reply", response);
                } else {
                    row.put("reply", null);
                }
                writer.write(MAPPER.writeValueAsString(row));
                writer.newLine();
            }
        }
    }

    private static void seed(Connection connection, JsonNode row) throws SQLException {
        String sql = """
                insert into WITHDRAWALS (withdrawReference, holder, amount, currency, appliedFee, destAmount, destSymbol, destAddress,
                  destNetwork, destNote, destTransactionRef, statusReason, status, applicator, withdrawType, attachment, createDate,
                  lastUpdateDate, transferMethod, otpRequired)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """;
        Object[] fields = {text(row, "withdraw_uuid"), text(row, "uuid"), number(row, "amount"), text(row, "currency"),
                number(row, "applied_fee"), number(row, "dest_amount"), text(row, "dest_symbol"), text(row, "dest_address"),
                text(row, "dest_network"), text(row, "dest_notes"), text(row, "dest_transaction_ref"), text(row, "status_reason"),
                text(row, "status"), text(row, "applicator"), row.path("withdraw_type").asText("ON_CHAIN"), text(row, "attachment"),
                date(row, "create_date"), date(row, "last_update_date"), text(row, "transfer_method"),
                row.has("otp_required") ? number(row, "otp_required") : BigDecimal.ZERO};
        try (var statement = connection.prepareStatement(sql)) {
            for (int index = 0; index < fields.length; index++) statement.setObject(index + 1, fields[index]);
            statement.executeUpdate();
        }
    }

    private static String text(JsonNode row, String name) {
        return row.path(name).asText(null);
    }

    private static BigDecimal number(JsonNode row, String name) {
        String value = text(row, name);
        return value == null ? null : new BigDecimal(value);
    }

    private static String date(JsonNode row, String name) {
        String value = text(row, name);
        return value == null ? null : value.replace(' ', 'T');
    }
}
