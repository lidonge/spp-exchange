import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.generated.apiswapcount.model.ReadUserSwapCountRequest;
import com.servpp.generated.apiswapcount.model.SwapCount;
import com.servpp.generated.apiswapcount.model.SwapCountFilter;
import com.servpp.generated.apiswapcount.service.SimpleCountSwapReservations;
import com.servpp.generated.apiswapcount.service.SimpleReadUserSwapCount;
import com.servpp.service.jdbc.DriverManagerJdbcDataSource;
import com.servpp.service.runtime.LocalGeneratedServiceRuntime;
import com.servpp.service.server.DefaultServiceContainer;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Map;

public final class ApiSwapCountHarness {
    public static void main(String[] args) throws Exception {
        var mapper = new ObjectMapper();
        var fixture = mapper.readTree(Path.of(args[0]).toFile());
        var source = new DriverManagerJdbcDataSource("org.h2.Driver", "jdbc:h2:mem:apiswapcount;DB_CLOSE_DELAY=-1", null, null);
        var runtime = LocalGeneratedServiceRuntime.jsonSnapshots(source, mapper, ignored -> null);
        Path resources = Path.of(args[2]).resolve("META-INF/spp");
        try (var catalog = Files.newInputStream(resources.resolve("app-ddl.properties"))) {
            runtime.loadAppDdlCatalog(catalog);
        }
        try (var physical = Files.newInputStream(resources.resolve("physical.properties"))) {
            runtime.loadPhysicalRuntimeCatalog(physical);
        }
        var services = DefaultServiceContainer.getInstance();
        var generated = runtime.getGeneratedServiceRuntime();
        generated.register(services, new SimpleCountSwapReservations());
        generated.register(services, new SimpleReadUserSwapCount());
        try (var connection = source.getConnection(); var insert = connection.prepareStatement("""
                insert into API_SWAP_RESERVATIONS (reference, holder, sourceAsset, destinationAsset, reservedAt, status)
                values (?, ?, ?, ?, ?, ?)
                """)) {
            for (var row : fixture.path("configuration").path("tables").path("reserved_transfer")) {
                insert.setString(1, text(row, "reserve_number"));
                insert.setString(2, text(row, "sender_uuid"));
                insert.setString(3, text(row, "source_symbol"));
                insert.setString(4, text(row, "dest_symbol"));
                insert.setBigDecimal(5, timestamp(text(row, "reserve_date")));
                insert.setString(6, text(row, "status"));
                insert.addBatch();
            }
            insert.executeBatch();
        }
        try (var writer = Files.newBufferedWriter(Path.of(args[1]))) {
            for (var checkpoint : fixture.get("checkpoints")) {
                var action = checkpoint.get("action");
                var filter = new SwapCountFilter();
                filter.setHolder(text(action, "user"));
                filter.setSourceAsset(text(action, "sourceSymbol"));
                filter.setDestinationAsset(text(action, "destSymbol"));
                filter.setStartTime(timestamp(text(action, "startTime")));
                filter.setEndTime(timestamp(text(action, "endTime")));
                filter.setStatus(action.has("status") ? text(action, "status") : "Committed");
                var request = new ReadUserSwapCountRequest();
                request.setSwapCountFilter(filter);
                request.setSwapCount(new SwapCount());
                runtime.executeGeneratedService("readUserSwapCount", request);
                writer.write(mapper.writeValueAsString(Map.of("id", text(checkpoint, "id"), "result", "DONE",
                        "reply", request.getSwapCount().getTotal().longValueExact())));
                writer.newLine();
            }
        }
    }

    private static String text(JsonNode node, String field) { return node.path(field).asText(null); }
    private static BigDecimal timestamp(String value) {
        return value == null ? null : BigDecimal.valueOf(LocalDateTime.parse(value.replace(' ', 'T')).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli());
    }
}
