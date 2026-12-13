import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.service.Service;
import com.servpp.service.jdbc.DriverManagerJdbcDataSource;
import com.servpp.service.runtime.LocalGeneratedServiceRuntime;
import com.servpp.service.server.DefaultServiceContainer;
import com.servpp.service.trace.ExecutionTrace;

import java.io.File;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.*;

/**
 * Replays the s29 api checkpoints: the api front end (parameter defaults, status default of the swap search, the pinned proxy's double decoding of JSON decimals)
 * in front of the generated wallethistory domain (H2, mapper SQL from the APP), the same scenarios as the backend replays s23 and s24.
 */
public class ApiHistoryHarness {
    private static final String PKG = "com.servpp.generated.wallethistory.";
    private static final ObjectMapper MAPPER = new ObjectMapper();

    public static void main(String[] args) throws Exception {
        JsonNode fixture = MAPPER.readTree(new File(args[0]));
        Path resources = Path.of(args[2]);
        Path classes = Path.of(args[3]);
        var dataSource = new DriverManagerJdbcDataSource("org.h2.Driver", "jdbc:h2:mem:wallethistory;DB_CLOSE_DELAY=-1", null, null);
        var runtime = LocalGeneratedServiceRuntime.jsonSnapshots(dataSource, MAPPER, ignored -> null);
        try (var catalog = Files.newInputStream(resources.resolve("META-INF/spp/app-ddl.properties"))) { runtime.loadAppDdlCatalog(catalog); }
        try (var physical = Files.newInputStream(resources.resolve("META-INF/spp/physical.properties"))) { runtime.loadPhysicalRuntimeCatalog(physical); }
        var loader = Thread.currentThread().getContextClassLoader();
        var generated = runtime.getGeneratedServiceRuntime();
        var services = DefaultServiceContainer.getInstance();
        try (var files = Files.walk(classes.resolve("com/servpp/generated/wallethistory/service"))) {
            for (Path file : files.filter(f -> f.getFileName().toString().startsWith("Simple") && f.toString().endsWith(".class")
                    && !f.getFileName().toString().contains("$")).sorted(Comparator.comparing((Path f) -> f.getFileName().toString().startsWith("SimpleRead")).thenComparing(Path::toString)).toList()) {
                String name = file.getFileName().toString().replace(".class", "");
                generated.register(services, (Service) loader.loadClass(PKG + "service." + name).getConstructor().newInstance());
            }
        }
        JsonNode tables = fixture.get("configuration").get("tables");
        var owners = new ArrayList<String[]>();
        try (Connection c = dataSource.getConnection()) {
            for (JsonNode a : tables.get("currency")) sql(c, "insert into HISTORY_ASSETS (code, scale, displayOrder) values (?, ?, ?)", a.get("symbol").asText(), BigDecimal.valueOf(a.get("precision").asInt()), BigDecimal.valueOf(a.get("display_order").asInt()));
            for (JsonNode o : tables.get("wallet_owner")) {
                String title = o.get("title").asText();
                String[] parts = title.split("\\|", -1);
                owners.add(new String[]{o.get("uuid").asText(), parts.length > 1 ? parts[1] : "", title});
            }
            var excluded = new java.util.HashSet<Integer>();
            for (JsonNode x : tables.get("wallet_stat_exclusion")) excluded.add(x.get("wallet_id").asInt());
            int walletId = 0;
            for (JsonNode w : tables.get("wallet")) {
                walletId++;
                String[] owner = owners.get(w.get("owner").asInt() - 1);
                sql(c, "insert into STAT_WALLETS (walletKey, holder, title, walletType, currency, balance, excluded) values (?,?,?,?,?,?,?)", "k" + walletId, owner[0], owner[2],
                        w.get("wallet_type").asText(), w.get("currency").asText(), new BigDecimal(w.get("balance").asText()), BigDecimal.valueOf(excluded.contains(walletId) ? 1 : 0));
            }
            for (JsonNode t : tables.get("user_transaction")) {
                String[] owner = owners.get(t.get("owner_id").asInt() - 1);
                sql(c, "insert into USER_TRANSACTIONS (entryNumber, holder, ownerName, currency, balance, balanceChange, category, description, postedAt) values (?,?,?,?,?,?,?,?,?)",
                        t.get("uuid").asText(), owner[0], owner[1], t.get("currency").asText(), new BigDecimal(t.get("balance").asText()), new BigDecimal(t.get("balance_change").asText()),
                        t.get("category").asText(), text(t, "description"), millis(t.get("date").asText().replace(' ', 'T')));
            }
            if (tables.has("reserved_transfer")) for (JsonNode r : tables.get("reserved_transfer"))
                sql(c, "insert into SWAP_ENTRIES (reserveNumber, sender, senderName, sourceSymbol, destSymbol, sourceAmount, reservedDestAmount, reservedAt, expiresAt, status, rate) values (?,?,?,?,?,?,?,?,?,?,?)",
                        r.get("reserve_number").asText(), r.get("sender_uuid").asText(), ownerName(owners, r.get("sender_uuid").asText()), r.get("source_symbol").asText(), r.get("dest_symbol").asText(),
                        new BigDecimal(r.get("source_amount").asText()), new BigDecimal(r.get("reserved_dest_amount").asText()), nullableMillis(r, "reserve_date"), nullableMillis(r, "exp_date"),
                        text(r, "status"), text(r, "rate") == null ? null : new BigDecimal(r.get("rate").asText()));
            int transferId = 0;
            for (JsonNode t : tables.get("transaction")) {
                transferId++;
                JsonNode source = tables.get("wallet").get(t.get("source_wallet").asInt() - 1), dest = tables.get("wallet").get(t.get("dest_wallet").asInt() - 1);
                String[] from = owners.get(source.get("owner").asInt() - 1), to = owners.get(dest.get("owner").asInt() - 1);
                sql(c, "insert into TRADE_ENTRIES (transferNumber, currency, sourceOwner, sourceOwnerName, destOwner, destOwnerName, amount, description, ref, postedAt, category) values (?,?,?,?,?,?,?,?,?,?,?)",
                        String.valueOf(transferId), source.get("currency").asText(), from[0], from[1], to[0], to[1], new BigDecimal(t.get("dest_amount").asText()), text(t, "description"),
                        t.get("transfer_ref").asText(), millis(t.get("transaction_date").asText().replace(' ', 'T')), t.get("transfer_category").asText());
            }
            for (JsonNode d : tables.get("deposits"))
                sql(c, "insert into PAYMENT_ENTRIES (reference, owner, ownerName, transactionRef, address, fee, direction, currency, amount, status, createdAt) values (?,?,?,?,?,?,?,?,?,?,?)", d.get("deposit_uuid").asText(), d.get("uuid").asText(), ownerName(owners, d.get("uuid").asText()),
                        text(d, "transaction_ref"), text(d, "source_address"), BigDecimal.ZERO, "DEPOSIT",
                        d.get("currency").asText(), new BigDecimal(d.get("amount").asText()), d.get("status").asText(), millis(d.get("create_date").asText().replace(' ', 'T')));
                        for (JsonNode w : tables.get("withdraws"))
                sql(c, "insert into PAYMENT_ENTRIES (reference, owner, ownerName, transactionRef, address, fee, direction, currency, amount, status, createdAt) values (?,?,?,?,?,?,?,?,?,?,?)", w.get("withdraw_uuid").asText(), w.get("uuid").asText(), ownerName(owners, w.get("uuid").asText()),
                        text(w, "dest_transaction_ref"), text(w, "dest_address"), new BigDecimal(w.get("applied_fee").asText()), "WITHDRAW",
                        w.get("currency").asText(), new BigDecimal(w.get("amount").asText()), w.get("status").asText(), millis(w.get("create_date").asText().replace(' ', 'T')));
        }
        try (var out = Files.newBufferedWriter(Path.of(args[1]))) {
            for (JsonNode checkpoint : fixture.get("checkpoints")) {
                JsonNode a = translate(checkpoint.get("action"));
                String method = a.get("method").asText();
                String scenario = switch (method) {
                    case "txHistory" -> "ReadUserTransactions";
                    case "txCount" -> "ReadUserTransactionCount";
                    case "tradeSummary" -> "ReadTradeSummary";
                    case "depositSummary" -> "ReadDepositSummary";
                    case "walletData" -> "ReadWalletData";
                    case "walletGroups" -> "ReadWalletGroups";
                    case "systemTotal" -> "ReadSystemTotal";
                    case "userTotal" -> "ReadUserTotal";
                    case "adminDeposit" -> "ReadAdminDeposits";
                    case "adminWithdraw" -> "ReadAdminWithdraws";
                    case "adminTx" -> "ReadUserTransactions";
                    case "adminSwap" -> "ReadAdminSwaps";
                    case "adminTrades" -> "ReadAdminTrades";
                    case "depositHistory" -> "ReadDepositHistory";
                    case "depositCount" -> "ReadDepositCount";
                    case "withdrawHistory" -> "ReadWithdrawHistory";
                    case "withdrawCount" -> "ReadWithdrawCount";
                    default -> "ReadWithdrawSummary";
                };
                var request = Class.forName(PKG + "model." + scenario + "Request", true, loader).getConstructor().newInstance();
                for (Method setter : request.getClass().getMethods()) {
                    if (!setter.getName().startsWith("set") || setter.getParameterCount() != 1) continue;
                    Class<?> type = setter.getParameterTypes()[0];
                    setter.invoke(request, type == List.class ? new ArrayList<>() : type.getConstructor().newInstance());
                }
                boolean swap = method.equals("adminSwap"), trades = method.equals("adminTrades");
                boolean admin = method.startsWith("admin") && !method.equals("adminTx") && !swap && !trades;
                if (swap) {
                    Object f = request.getClass().getMethod("getSwapFilter").invoke(request);
                    if (a.has("user")) set(f, "Holder", String.class, a.get("user").asText());
                    if (a.has("sourceSymbol")) set(f, "SourceSymbol", String.class, a.get("sourceSymbol").asText());
                    if (a.has("destSymbol")) set(f, "DestSymbol", String.class, a.get("destSymbol").asText());
                    if (a.has("status")) set(f, "Status", String.class, a.get("status").asText());
                    if (a.has("startTime")) set(f, "StartTime", BigDecimal.class, BigDecimal.valueOf(millis(a.get("startTime").asText())));
                    if (a.has("endTime")) set(f, "EndTime", BigDecimal.class, BigDecimal.valueOf(millis(a.get("endTime").asText())));
                    set(f, "Ascending", Boolean.class, a.path("ascending").asBoolean(false));
                    set(f, "Limit", BigDecimal.class, BigDecimal.valueOf(a.path("limit").asInt(10)));
                    set(f, "Offset", BigDecimal.class, BigDecimal.valueOf(a.path("offset").asInt(0)));
                }
                if (trades) {
                    Object f = request.getClass().getMethod("getTradeFilter").invoke(request);
                    if (a.has("currency")) set(f, "Currency", String.class, a.get("currency").asText());
                    if (a.has("startTime")) set(f, "StartTime", BigDecimal.class, BigDecimal.valueOf(millis(a.get("startTime").asText())));
                    if (a.has("endTime")) set(f, "EndTime", BigDecimal.class, BigDecimal.valueOf(millis(a.get("endTime").asText())));
                    set(f, "Ascending", Boolean.class, a.path("ascending").asBoolean(false));
                    set(f, "Limit", BigDecimal.class, BigDecimal.valueOf(a.path("limit").asInt(10)));
                    set(f, "Offset", BigDecimal.class, BigDecimal.valueOf(a.path("offset").asInt(0)));
                }
                boolean stats = method.equals("walletData") || method.equals("walletGroups") || method.endsWith("Total");
                Object filter = swap || trades ? null : request.getClass().getMethod(admin ? "getAdminFilter" : stats ? "getStatFilter" : "getFilter").invoke(request);
                if (stats) {
                    if (a.has("uuid")) set(filter, "Holder", String.class, a.get("uuid").asText());
                    if (a.has("walletType")) set(filter, "WalletType", String.class, a.get("walletType").asText());
                    if (a.has("currency")) set(filter, "Currency", String.class, a.get("currency").asText());
                    set(filter, "ExcludeSystem", Boolean.class, a.path("excludeSystem").asBoolean(false));
                    set(filter, "Limit", BigDecimal.class, BigDecimal.valueOf(a.path("limit").asInt(1000)));
                    set(filter, "Offset", BigDecimal.class, BigDecimal.valueOf(a.path("offset").asInt(0)));
                }
                boolean history = method.startsWith("tx") || method.equals("adminTx") || method.endsWith("History") || method.endsWith("Count");
                if (admin) {
                    if (a.has("uuid")) set(filter, "Holder", String.class, a.get("uuid").asText());
                    if (a.has("currency")) set(filter, "Currency", String.class, a.get("currency").asText());
                    if (a.has("address")) set(filter, "Address", String.class, a.get("address").asText());
                    if (a.has("transactionRef")) set(filter, "TransactionRef", String.class, a.get("transactionRef").asText());
                    if (a.has("reference")) set(filter, "Reference", String.class, a.get("reference").asText());
                    var statuses = new ArrayList<String>();
                    if (a.has("status")) statuses.add(a.get("status").asText());
                    if (a.has("statuses")) for (JsonNode s : a.get("statuses")) statuses.add(s.asText());
                    for (String code : statuses) {
                        Object item = Class.forName(PKG + "model.StatusItem", true, loader).getConstructor().newInstance();
                        set(item, "Code", String.class, code);
                        ((List<Object>) list(request, "getStatusItems")).add(item);
                    }
                    if (a.has("startTime")) set(filter, "StartTime", BigDecimal.class, BigDecimal.valueOf(millis(a.get("startTime").asText())));
                    if (a.has("endTime")) set(filter, "EndTime", BigDecimal.class, BigDecimal.valueOf(millis(a.get("endTime").asText())));
                    set(filter, "Ascending", Boolean.class, a.path("ascending").asBoolean(false));
                    set(filter, "Limit", BigDecimal.class, BigDecimal.valueOf(a.path("size").asInt(10000)));
                    set(filter, "Offset", BigDecimal.class, BigDecimal.valueOf(a.path("offset").asInt(0)));
                }
                if (!stats && !admin && !swap && !trades) {
                { if (a.has("user") || a.has("uuid")) set(filter, "User", String.class, history ? a.get("user").asText() : a.get("uuid").asText()); }
                if (a.has("currency")) set(filter, "Currency", String.class, a.get("currency").asText());
                if (a.has("status")) set(filter, "Status", String.class, a.get("status").asText());
                if (a.has("category")) set(filter, "Category", String.class, a.get("category").asText());
                if (a.has("startTime")) set(filter, "StartTime", BigDecimal.class, BigDecimal.valueOf(millis(a.get("startTime").asText())));
                if (a.has("endTime")) set(filter, "EndTime", BigDecimal.class, BigDecimal.valueOf(millis(a.get("endTime").asText())));
                set(filter, "Ascending", Boolean.class, a.path("ascending").asBoolean(false));
                if (a.has("limit")) { if (!a.get("limit").isNull()) set(filter, "Limit", BigDecimal.class, BigDecimal.valueOf(a.get("limit").asInt())); }
                else if (history) set(filter, "Limit", BigDecimal.class, BigDecimal.TEN);
                if (history) set(filter, "Offset", BigDecimal.class, BigDecimal.valueOf(a.path("offset").asInt(0)));
                }
                String result = "DONE";
                Object reply = null;
                try (var capture = ExecutionTrace.capture()) {
                    try { runtime.executeGeneratedService(decap(scenario), request); } catch (RuntimeException failure) { result = "ERROR:" + failure; }
                    if (result.equals("DONE") && capture.failure() != null) result = String.valueOf(capture.failure().message());
                }
                if (result.equals("DONE")) {
                    var rows = new ArrayList<String>();
                    switch (method) {
                        case "txHistory", "adminTx" -> { for (Object r : list(request, "getHistoryRows")) rows.add(String.join("|", s(r, "EntryNumber"), s(r, "Holder"), s(r, "OwnerName"), s(r, "Currency"), historyDecimal(r, "Balance", a.path("walletWire").asBoolean()), historyDecimal(r, "BalanceChange", a.path("walletWire").asBoolean()),
                                s(r, "Category"), s(r, "Description"), LocalDateTime.ofInstant(Instant.ofEpochMilli(((BigDecimal) get(r, "PostedAt")).longValue()), ZoneId.systemDefault()).toString())); reply = rows; }
                        case "walletData" -> { for (Object r : list(request, "getStatWalletRows")) rows.add(String.join("|", s(r, "Holder"), s(r, "Title"), s(r, "WalletType"), s(r, "Currency"), dec(r, "Balance")));
                            reply = a.path("sizeOnly").asBoolean(false) ? (Object) rows.size() : sorted(rows); }
                        case "walletGroups" -> { for (Object r : list(request, "getStatGroupRows")) rows.add(String.join("|", s(r, "Holder"), s(r, "Title"), s(r, "Currency"), statDecimal(r, "Free"), statDecimal(r, "Locked"), statDecimal(r, "PendingWithdraw")));
                            reply = a.path("sizeOnly").asBoolean(false) ? (Object) rows.size() : sorted(rows); }
                        case "systemTotal", "userTotal" -> { for (Object r : list(request, "getStatTotalRows")) rows.add(s(r, "Currency") + ":" + statDecimal(r, "Balance"));
                            reply = method.equals("systemTotal") ? sorted(rows) : rows; }
                        case "adminSwap" -> { for (Object r : list(request, "getSwapEntries")) rows.add(String.join("|", s(r, "ReserveNumber"), s(r, "SourceSymbol"), s(r, "DestSymbol"), s(r, "Sender"), s(r, "SenderName"),
                                dec(r, "SourceAmount"), dec(r, "ReservedDestAmount"), localOrNull(r, "ReservedAt"), localOrNull(r, "ExpiresAt"), s(r, "Status"), decOrNull(r, "Rate")));
                            if (a.path("tokenUser").asBoolean(false)) rows.replaceAll(x -> { var f = new ArrayList<>(java.util.Arrays.asList(x.split("\\|", -1))); f.remove(4); return String.join("|", f); });
                            reply = a.path("countOnly").asBoolean(false) ? (Object) (long) rows.size() : rows; }
                        case "adminTrades" -> { for (Object r : list(request, "getAdminTradeRows")) rows.add(String.join("|", s(r, "TransferNumber"), s(r, "Currency"), s(r, "SourceOwner"), s(r, "SourceOwnerName"), s(r, "DestOwner"), s(r, "DestOwnerName"),
                                dec(r, "Amount"), s(r, "Description"), s(r, "Ref"), localOrNull(r, "PostedAt"))); reply = rows; }
                        case "adminDeposit", "adminWithdraw" -> { for (Object r : list(request, "getAdminPaymentRows")) rows.add(String.join("|", s(r, "Reference"), s(r, "Owner"), s(r, "OwnerName"), s(r, "Currency"), dec(r, "Amount"), s(r, "Status"),
                                LocalDateTime.ofInstant(Instant.ofEpochMilli(((BigDecimal) get(r, "CreatedAt")).longValue()), ZoneId.systemDefault()).toString(), s(r, "TransactionRef"), s(r, "Address"), dec(r, "Fee"))); reply = rows; }
                        case "depositHistory", "withdrawHistory" -> { for (Object r : list(request, "getPaymentRows")) rows.add(String.join("|", s(r, "Reference"), s(r, "Owner"), s(r, "Currency"), dec(r, "Amount"), s(r, "Status"),
                                LocalDateTime.ofInstant(Instant.ofEpochMilli(((BigDecimal) get(r, "CreatedAt")).longValue()), ZoneId.systemDefault()).toString())); reply = rows; }
                        case "txCount", "depositCount", "withdrawCount" -> reply = ((BigDecimal) get(request.getClass().getMethod("getHistoryCount").invoke(request), "Total")).longValue();
                        default -> { for (Object r : list(request, "getSummaryRows")) rows.add(s(r, "Currency") + ":" + dec(r, "Amount")); reply = rows; }
                    }
                }
                var row = new LinkedHashMap<String, Object>();
                row.put("result", result); row.put("reply", reply); row.put("id", checkpoint.get("id").asText());
                out.write(MAPPER.writeValueAsString(row));
                out.newLine();
            }
        }
    }

    /**
     * The api layer in front of the backend: the controller defaults (limit 10, offset 0, absent ascending is false), the user taken from the token, the
     * admin swap search default status Committed (the api request class), and the backend method each api endpoint calls.
     */
    private static JsonNode translate(JsonNode api) {
        var a = MAPPER.createObjectNode();
        String method = api.get("method").asText();
        a.put("method", switch (method) {
            case "apiTransactions" -> "txHistory";
            case "apiTransactionsCount" -> "txCount";
            case "apiDeposits" -> "depositHistory";
            case "apiDepositsCount" -> "depositCount";
            case "apiWithdraws" -> "withdrawHistory";
            case "apiWithdrawsCount" -> "withdrawCount";
            case "apiTradeSummary" -> "tradeSummary";
            case "apiDepositSummary" -> "depositSummary";
            case "apiWithdrawSummary" -> "withdrawSummary";
            case "apiAdminSummary", "walletAdminTransactions" -> "adminTx";
            case "apiAdminSwaps", "apiUserSwaps", "apiUserSwapsCount" -> "adminSwap";
            case "apiAdminTrades" -> "adminTrades";
            case "apiAdminWallets" -> "walletGroups";
            case "apiAdminSystemTotal" -> "systemTotal";
            case "apiAdminUsersTotal" -> "userTotal";
            default -> throw new IllegalArgumentException(method);
        });
        boolean summary = method.endsWith("Summary") && !method.equals("apiAdminSummary");
        boolean counting = method.endsWith("Count");
        if (method.equals("walletAdminTransactions")) a.put("walletWire", true);
        if (method.startsWith("apiUserSwaps")) a.put("tokenUser", true);
        if (method.equals("apiUserSwapsCount")) a.put("countOnly", true);
        if (summary) a.put("uuid", api.get("user").asText());
        else if (api.hasNonNull("user")) a.put("user", api.get("user").asText());
        if (api.hasNonNull("userId")) a.put("user", api.get("userId").asText());
        for (String f : new String[]{"currency", "category", "status", "startTime", "endTime", "sourceSymbol", "destSymbol", "uuid", "excludeSystem"})
            if (api.hasNonNull(f)) a.set(f, api.get(f));
        if (api.hasNonNull("coin")) a.set("currency", api.get("coin"));
        if (api.hasNonNull("ascendingByTime") && api.get("ascendingByTime").asBoolean()) a.put("ascending", true);
        if (method.startsWith("apiAdminSwaps") || method.startsWith("apiUserSwaps")) { if (!api.has("status")) a.put("status", "Committed"); }
        if (summary) { if (api.hasNonNull("limit")) a.set("limit", api.get("limit")); }
        else if (method.equals("apiUserSwapsCount")) { a.put("limit", 1000000); a.put("offset", 0); }
        else if (!counting) {
            a.put("limit", api.hasNonNull("limit") ? api.get("limit").asInt() : 10);
            a.put("offset", api.hasNonNull("offset") ? api.get("offset").asInt() : 0);
        }
        return a;
    }

    private static List<String> sorted(List<String> rows) { var copy = new ArrayList<>(rows); java.util.Collections.sort(copy); return copy; }
    private static List<?> list(Object request, String getter) throws Exception { return (List<?>) request.getClass().getMethod(getter).invoke(request); }
    private static Object get(Object o, String property) throws Exception { return o.getClass().getMethod("get" + property).invoke(o); }
    private static String s(Object o, String property) throws Exception { return String.valueOf(get(o, property)); }
    /** The pinned api proxy decodes a decimal with a fraction inside a JSON object through an IEEE double (digits past 17 significant are lost). */
    private static String viaDouble(BigDecimal v) {
        BigDecimal plain = v.stripTrailingZeros();
        return (plain.scale() > 0 ? BigDecimal.valueOf(plain.doubleValue()) : plain).stripTrailingZeros().toPlainString();
    }
    private static String dec(Object o, String property) throws Exception { return viaDouble((BigDecimal) get(o, property)); }
    private static String historyDecimal(Object o, String property, boolean walletWire) throws Exception {
        BigDecimal value = (BigDecimal) get(o, property);
        return walletWire ? value.stripTrailingZeros().toPlainString() : viaDouble(value);
    }
    private static String statDecimal(Object o, String property) throws Exception {
        return BigDecimal.valueOf(((BigDecimal) get(o, property)).doubleValue()).stripTrailingZeros().toPlainString();
    }
    private static String decOrNull(Object o, String property) throws Exception { Object v = get(o, property); return v == null ? "null" : viaDouble((BigDecimal) v); }
    private static String localOrNull(Object o, String property) throws Exception {
        Object v = get(o, property);
        return v == null ? "null" : LocalDateTime.ofInstant(Instant.ofEpochMilli(((BigDecimal) v).longValue()), ZoneId.systemDefault()).toString();
    }
    private static Long nullableMillis(JsonNode node, String field) { return text(node, field) == null ? null : millis(node.get(field).asText().replace(' ', 'T')); }
    private static String decap(String s) { return Character.toLowerCase(s.charAt(0)) + s.substring(1); }
    private static void set(Object target, String property, Class<?> type, Object value) throws Exception { target.getClass().getMethod("set" + property, type).invoke(target, value); }
    private static String text(JsonNode node, String field) { return !node.has(field) || node.get(field).isNull() ? null : node.get(field).asText(); }
    private static String ownerName(List<String[]> owners, String uuid) { for (String[] o : owners) if (o[0].equals(uuid)) return o[1]; return null; }
    private static long millis(String local) { return LocalDateTime.parse(local).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(); }

    private static void sql(Connection c, String statement, Object... values) throws Exception {
        try (PreparedStatement p = c.prepareStatement(statement)) {
            for (int i = 0; i < values.length; i++) p.setObject(i + 1, values[i]);
            p.executeUpdate();
        }
    }
}
