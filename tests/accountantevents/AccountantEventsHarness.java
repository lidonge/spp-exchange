import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.generated.accountantevents.model.RouteAccountantOrderEventRequest;
import com.servpp.generated.accountantevents.service.SimpleRouteAccountantOrderEvent;
import com.servpp.generated.accountantevents.service.SimpleSelectAccountantOrderAction;
import com.servpp.service.jdbc.DriverManagerJdbcDataSource;
import com.servpp.service.test.GeneratedApp;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

public final class AccountantEventsHarness {
    public static void main(String[] args) throws Exception {
        var mapper = new ObjectMapper();
        var fixture = mapper.readTree(Path.of(args[0]).toFile());
        var source = new DriverManagerJdbcDataSource("org.h2.Driver", "jdbc:h2:mem:accountantevents;DB_CLOSE_DELAY=-1", null, null);
        var runtime = GeneratedApp.boot(source, mapper).installOnlyApplication();
        try (var writer = Files.newBufferedWriter(Path.of(args[1]))) {
            for (var checkpoint : fixture.get("checkpoints")) {
                var input = Map.of("accountantOrderEvent", Map.of("kind", checkpoint.path("action").get("kind").asText()));
                var request = mapper.convertValue(input, RouteAccountantOrderEventRequest.class);
                runtime.execute("routeAccountantOrderEvent", request);
                String action = request.getAccountantOrderEvent().getAction().toString();
                var outgoing = action.equals("IGNORE") ? List.of() : List.of(action);
                writer.write(mapper.writeValueAsString(Map.of("id", checkpoint.get("id").asText(), "result", "DONE", "reply", outgoing)));
                writer.newLine();
            }
        }
    }
}
