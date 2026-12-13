import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.generated.apiactivity.model.ActivityLookup;
import com.servpp.generated.apiactivity.model.ReadDailyActivityRequest;
import com.servpp.generated.apiactivity.service.SimpleFindDailyActivity;
import com.servpp.generated.apiactivity.service.SimpleReadDailyActivity;
import com.servpp.service.jdbc.DriverManagerJdbcDataSource;
import com.servpp.service.runtime.LocalGeneratedServiceRuntime;
import com.servpp.service.server.DefaultServiceContainer;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public final class ApiActivityHarness {
    public static void main(String[] args) throws Exception {
        var mapper = new ObjectMapper();
        var fixture = mapper.readTree(Path.of(args[0]).toFile());
        var source = new DriverManagerJdbcDataSource("org.h2.Driver", "jdbc:h2:mem:apiactivity;DB_CLOSE_DELAY=-1", null, null);
        var runtime = LocalGeneratedServiceRuntime.jsonSnapshots(source, mapper, ignored -> null);
        Path resources = Path.of(args[2]).resolve("META-INF/spp");
        try (var catalog = Files.newInputStream(resources.resolve("app-ddl.properties"))) {
            runtime.loadAppDdlCatalog(catalog);
        }
        try (var physical = Files.newInputStream(resources.resolve("physical.properties"))) {
            runtime.loadPhysicalRuntimeCatalog(physical);
        }
        var generated = runtime.getGeneratedServiceRuntime();
        var services = DefaultServiceContainer.getInstance();
        generated.register(services, new SimpleFindDailyActivity());
        generated.register(services, new SimpleReadDailyActivity());
        try (var connection = source.getConnection()) {
            seed(connection, fixture.path("configuration").path("activity"));
        }
        try (var writer = Files.newBufferedWriter(Path.of(args[1]))) {
            for (var checkpoint : fixture.get("checkpoints")) {
                var lookup = new ActivityLookup();
                lookup.setHolder(checkpoint.path("action").get("user").asText());
                var request = new ReadDailyActivityRequest();
                request.setActivityLookup(lookup);
                request.setActivityTotals(new ArrayList<>());
                runtime.executeGeneratedService("readDailyActivity", request);
                var days = request.getActivityTotals().stream().map(row -> List.of(row.getActivityDay().longValueExact(),
                        plain(row.getTotalBalance()), plain(row.getTotalWithdraw()), plain(row.getTotalDeposit()),
                        plain(row.getTotalTrade()), plain(row.getTotalOrder()))).toList();
                writer.write(mapper.writeValueAsString(Map.of("id", checkpoint.get("id").asText(), "result", "DONE", "reply", days)));
                writer.newLine();
            }
        }
    }

    private static void seed(Connection connection, JsonNode activity) throws Exception {
        try (var insert = connection.prepareStatement("insert into API_ACTIVITY_SAMPLES (holder, activityDay, activityKind, sourceOrder, amount) values (?, ?, ?, ?, ?)")) {
            for (var users = activity.fields(); users.hasNext(); ) {
                var user = users.next();
                for (var kinds = user.getValue().fields(); kinds.hasNext(); ) {
                    var kind = kinds.next();
                    int order = 0;
                    for (var row : kind.getValue()) {
                        insert.setString(1, user.getKey());
                        insert.setLong(2, LocalDate.parse(row.get("date").asText()).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli());
                        insert.setString(3, kind.getKey());
                        insert.setInt(4, order++);
                        insert.setBigDecimal(5, new BigDecimal(row.get("totalAmount").asText()));
                        insert.addBatch();
                    }
                }
            }
            insert.executeBatch();
        }
    }

    private static String plain(BigDecimal value) {
        return value.stripTrailingZeros().toPlainString();
    }
}
