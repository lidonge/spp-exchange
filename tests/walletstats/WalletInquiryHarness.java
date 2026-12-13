import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.service.jdbc.DriverManagerJdbcDataSource;
import com.servpp.service.runtime.LocalGeneratedServiceRuntime;
import com.servpp.service.server.DefaultServiceContainer;
import com.servpp.service.Service;
import com.servpp.service.trace.ExecutionTrace;

import java.io.File;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.*;

/** Replays the s21 withdraw-limit checkpoints on the generated walletinquiry domain (H2, mapper SQL from the APP). */
public class WalletInquiryHarness {
    private static final String PKG = "com.servpp.generated.walletinquiry.";
    private static final ObjectMapper MAPPER = new ObjectMapper();

    public static void main(String[] args) throws Exception {
        JsonNode fixture = MAPPER.readTree(new File(args[0]));
        Path resources = Path.of(args[2]);
        Path classes = Path.of(args[3]);
        var dataSource = new DriverManagerJdbcDataSource("org.h2.Driver", "jdbc:h2:mem:walletinquiry;DB_CLOSE_DELAY=-1", null, null);
        var runtime = LocalGeneratedServiceRuntime.jsonSnapshots(dataSource, MAPPER, ignored -> null);
        try (var catalog = Files.newInputStream(resources.resolve("META-INF/spp/app-ddl.properties"))) { runtime.loadAppDdlCatalog(catalog); }
        try (var physical = Files.newInputStream(resources.resolve("META-INF/spp/physical.properties"))) { runtime.loadPhysicalRuntimeCatalog(physical); }
        var loader = Thread.currentThread().getContextClassLoader();
        var generated = runtime.getGeneratedServiceRuntime();
        var services = DefaultServiceContainer.getInstance();
        try (var files = Files.walk(classes.resolve("com/servpp/generated/walletinquiry/service"))) {
            for (Path file : files.filter(f -> f.getFileName().toString().startsWith("Simple") && f.toString().endsWith(".class")
                    && !f.getFileName().toString().contains("$")).sorted(Comparator.comparing((Path f) -> f.getFileName().toString().equals("SimpleCanWithdraw.class")).thenComparing(Path::toString)).toList()) {
                String name = file.getFileName().toString().replace(".class", "");
                generated.register(services, (Service) loader.loadClass(PKG + "service." + name).getConstructor().newInstance());
            }
        }
        long now = System.currentTimeMillis();
        var owners = new ArrayList<String>();
        var wallets = new ArrayList<String[]>();
        try (Connection c = dataSource.getConnection()) {
            JsonNode tables = fixture.get("configuration").get("tables");
            for (JsonNode currency : tables.get("currency")) sql(c, "insert into INQUIRY_ASSETS (code) values (?)", currency.get("symbol").asText());
            for (JsonNode o : tables.get("wallet_owner")) {
                owners.add(o.get("uuid").asText());
                sql(c, "insert into INQUIRY_OWNERS (uuid, level) values (?, ?)", o.get("uuid").asText(), o.get("level").asText());
            }
            for (JsonNode w : tables.get("wallet")) {
                String owner = owners.get(w.get("owner").asInt() - 1);
                String account = owner + "|" + w.get("currency").asText() + "|" + w.get("wallet_type").asText();
                wallets.add(new String[]{owner, w.get("currency").asText(), w.get("wallet_type").asText(), account});
                sql(c, "insert into INQUIRY_WALLETS (account, balance) values (?, ?)", account, new BigDecimal(w.get("balance").asText()));
            }
            int n = 0;
            for (JsonNode l : tables.get("wallet_limits")) {
                String owner = l.get("owner").isNull() ? null : owners.get(l.get("owner").asInt() - 1);
                String account = l.get("wallet_id").isNull() ? null : wallets.get(l.get("wallet_id").asInt() - 1)[3];
                sql(c, "insert into WITHDRAW_LIMITS (limitKey, action, level, owner, asset, kind, account, dailyTotal, dailyCount, monthlyTotal, monthlyCount)"
                                + " values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", "L" + (++n), text(l, "action"), text(l, "level"), owner, text(l, "currency"),
                        text(l, "wallet_type"), account, decimal(l, "daily_total"), decimal(l, "daily_count"), decimal(l, "monthly_total"), decimal(l, "monthly_count"));
            }
            for (JsonNode t : tables.get("transaction")) {
                String[] source = wallets.get(t.get("source_wallet").asInt() - 1);
                long at = LocalDateTime.now().minus(Duration.parse(t.get("transaction_date").asText().substring(4))).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
                sql(c, "insert into WALLET_LEDGER (reference, sourceOwner, asset, sourceKind, sourceAccount, sourceAmount, postedAt) values (?, ?, ?, ?, ?, ?, ?)",
                        t.get("transfer_ref").asText(), source[0], source[1], source[2], source[3], new BigDecimal(t.get("source_amount").asText()), BigDecimal.valueOf(at));
            }
        }
        long dayStart = LocalDateTime.now().minusDays(1).withHour(0).withMinute(0).withSecond(0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
        long monthStart = LocalDateTime.now().minusMonths(1).withDayOfMonth(1).withHour(0).withMinute(0).withSecond(0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
        try (var out = Files.newBufferedWriter(Path.of(args[1]))) {
            for (JsonNode checkpoint : fixture.get("checkpoints")) {
                JsonNode a = checkpoint.get("action");
                var request = Class.forName(PKG + "model.CanWithdrawRequest", true, loader).getConstructor().newInstance();
                for (Method setter : request.getClass().getMethods()) {
                    if (!setter.getName().startsWith("set") || setter.getParameterCount() != 1) continue;
                    Class<?> type = setter.getParameterTypes()[0];
                    setter.invoke(request, type == List.class ? new ArrayList<>() : type.getConstructor().newInstance());
                }
                Object inquiry = request.getClass().getMethod("getInquiry").invoke(request);
                set(inquiry, "Owner", String.class, a.get("uuid").asText());
                set(inquiry, "Asset", String.class, a.get("currency").asText());
                set(inquiry, "Kind", String.class, a.get("walletType").asText());
                set(inquiry, "Account", String.class, a.get("uuid").asText() + "|" + a.get("currency").asText() + "|" + a.get("walletType").asText());
                set(inquiry, "Amount", BigDecimal.class, new BigDecimal(a.get("amount").asText()));
                set(inquiry, "MainAsset", String.class, "BTC");
                set(inquiry, "DayStart", BigDecimal.class, BigDecimal.valueOf(dayStart));
                set(inquiry, "MonthStart", BigDecimal.class, BigDecimal.valueOf(monthStart));
                set(inquiry, "Now", BigDecimal.class, BigDecimal.valueOf(now));
                String result = "DONE";
                Object reply = null;
                try (var capture = ExecutionTrace.capture()) {
                    try {
                        runtime.executeGeneratedService("canWithdraw", request);
                    } catch (RuntimeException failure) {
                        result = code(failure);
                    }
                    if (result.equals("DONE") && capture.failure() != null) result = String.valueOf(capture.failure().message());
                }
                if (result.equals("DONE")) {
                    Object allowed;
                    try { allowed = inquiry.getClass().getMethod("getAllowed").invoke(inquiry); } catch (NoSuchMethodException e) { allowed = inquiry.getClass().getMethod("isAllowed").invoke(inquiry); }
                    reply = Map.of("result", Boolean.TRUE.equals(allowed));
                }
                var row = new LinkedHashMap<String, Object>();
                row.put("result", result); row.put("reply", reply); row.put("id", checkpoint.get("id").asText());
                out.write(MAPPER.writeValueAsString(row));
                out.newLine();
            }
        }
    }

    private static String code(RuntimeException failure) {
        for (Throwable t = failure; t != null; t = t.getCause()) {
            try { return String.valueOf(t.getClass().getMethod("getCode").invoke(t)); } catch (ReflectiveOperationException ignored) { }
        }
        return "ERROR:" + failure;
    }

    private static void set(Object target, String property, Class<?> type, Object value) throws Exception {
        target.getClass().getMethod("set" + property, type).invoke(target, value);
    }

    private static String text(JsonNode node, String field) { return node.get(field).isNull() ? null : node.get(field).asText(); }
    private static BigDecimal decimal(JsonNode node, String field) { return node.get(field).isNull() ? null : new BigDecimal(node.get(field).asText()); }

    private static void sql(Connection c, String statement, Object... values) throws Exception {
        try (PreparedStatement p = c.prepareStatement(statement)) {
            for (int i = 0; i < values.length; i++) p.setObject(i + 1, values[i]);
            p.executeUpdate();
        }
    }
}
