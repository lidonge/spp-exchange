import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.generated.walletvaluation.model.EstimateWalletValueRequest;
import com.servpp.generated.walletvaluation.model.UnpricedAsset;
import com.servpp.generated.walletvaluation.model.ValuationRequest;
import com.servpp.generated.walletvaluation.model.ValuationTotal;
import com.servpp.service.Service;
import com.servpp.service.jdbc.DriverManagerJdbcDataSource;
import com.servpp.service.runtime.LocalGeneratedServiceRuntime;
import com.servpp.service.server.DefaultServiceContainer;
import com.servpp.service.trace.ExecutionTrace;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;

/** Replays the estimated-value endpoint through the generated SQL-bound S++ services. */
public final class WalletValuationHarness {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String PACKAGE = "com.servpp.generated.walletvaluation.service.";

    public static void main(String[] args) throws Exception {
        JsonNode fixture = MAPPER.readTree(Path.of(args[0]).toFile());
        var dataSource = new DriverManagerJdbcDataSource("org.h2.Driver", "jdbc:h2:mem:walletvaluation;DB_CLOSE_DELAY=-1", null, null);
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
            for (Path path : classes.sorted(Comparator.comparing(path -> path.getFileName().toString().startsWith("SimpleEstimate"))).toList()) {
                String name = path.getFileName().toString();
                if (name.startsWith("Simple") && name.endsWith(".class") && !name.contains("$")) {
                    var service = Class.forName(PACKAGE + name.substring(0, name.length() - 6));
                    runtime.getGeneratedServiceRuntime().register(services, (Service) service.getConstructor().newInstance());
                }
            }
        }
        try (var connection = dataSource.getConnection()) {
            seed(connection, fixture.get("configuration"));
        }
        try (var writer = Files.newBufferedWriter(Path.of(args[1]))) {
            for (JsonNode checkpoint : fixture.get("checkpoints")) {
                JsonNode action = checkpoint.get("action");
                String quote = action.get("quoteAsset").asText().toUpperCase(Locale.ROOT);
                var filter = new ValuationRequest();
                filter.setQuote(quote);
                filter.setOwner(action.get("user").asText());
                var request = new EstimateWalletValueRequest();
                request.setValuationRequest(filter);
                request.setValuationTotal(new ValuationTotal());
                request.setUnpricedAssets(new ArrayList<>());
                var reply = new LinkedHashMap<String, Object>();
                reply.put("id", checkpoint.get("id").asText());
                try (var capture = ExecutionTrace.capture()) {
                    runtime.executeGeneratedService("estimateWalletValue", request);
                    if (capture.failure() == null) {
                        reply.put("result", "DONE");
                        reply.put("reply", List.of(request.getValuationTotal().getEstimatedValue().stripTrailingZeros().toPlainString(), quote,
                                request.getUnpricedAssets().stream().map(UnpricedAsset::getAsset).toList()));
                    } else if ("WalletOwnerNotFound".equals(capture.failure().message())) {
                        reply.put("result", "HTTP 404");
                        reply.put("reply", null);
                    } else {
                        throw new IllegalStateException(String.valueOf(capture.failure()));
                    }
                }
                writer.write(MAPPER.writeValueAsString(reply));
                writer.newLine();
            }
        }
    }

    private static void seed(Connection connection, JsonNode fixture) throws SQLException {
        JsonNode tables = fixture.get("tables");
        var scales = new HashMap<String, Integer>();
        for (JsonNode currency : tables.get("currency")) {
            scales.put(currency.get("symbol").asText(), currency.get("precision").asInt());
        }
        var owners = new ArrayList<String>();
        for (JsonNode owner : tables.get("wallet_owner")) {
            String uuid = owner.get("uuid").asText();
            owners.add(uuid);
            insert(connection, "insert into VALUATION_OWNERS (owner) values (?)", uuid);
        }
        int id = 0;
        for (JsonNode wallet : tables.get("wallet")) {
            String symbol = wallet.get("currency").asText();
            insert(connection, "insert into VALUATION_WALLETS (registrationOrder, owner, asset, walletType, balance, precisionDigits) values (?, ?, ?, ?, ?, ?)",
                    ++id, owners.get(wallet.get("owner").asInt() - 1), symbol, wallet.get("wallet_type").asText(),
                    new BigDecimal(wallet.get("balance").asText()), scales.get(symbol));
        }
        for (var prices = fixture.get("marketPrices").fields(); prices.hasNext(); ) {
            var price = prices.next();
            BigDecimal bid = price.getValue().isNull() ? null : new BigDecimal(price.getValue().asText()).stripTrailingZeros();
            if (bid != null && bid.scale() > 0) bid = BigDecimal.valueOf(bid.doubleValue());
            insert(connection, "insert into VALUATION_BIDS (pair, bid) values (?, ?)", price.getKey(), bid);
        }
    }

    private static void insert(Connection connection, String sql, Object... values) throws SQLException {
        try (var statement = connection.prepareStatement(sql)) {
            for (int index = 0; index < values.length; index++) statement.setObject(index + 1, values[index]);
            statement.executeUpdate();
        }
    }
}
