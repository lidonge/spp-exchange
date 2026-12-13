import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.generated.accountantpricing.model.AccountantQuoteSettings;
import com.servpp.generated.accountantpricing.model.AccountantSellRate;
import com.servpp.generated.accountantpricing.model.PlanAccountantQuoteRefreshRequest;
import com.servpp.generated.accountantpricing.model.PrepareAccountantRateRequest;
import com.servpp.generated.accountantpricing.service.SimpleChooseAccountantQuotes;
import com.servpp.generated.accountantpricing.service.SimpleChooseAccountantRate;
import com.servpp.generated.accountantpricing.service.SimplePlanAccountantQuoteRefresh;
import com.servpp.generated.accountantpricing.service.SimplePrepareAccountantRate;
import com.servpp.service.jdbc.DriverManagerJdbcDataSource;
import com.servpp.service.runtime.LocalGeneratedServiceRuntime;
import com.servpp.service.server.DefaultServiceContainer;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;

public final class AccountantPricingHarness {
    record Price(String base, BigDecimal sell) {}
    record Rate(String base, String quote, BigDecimal value) {}
    private static final class QuoteUnavailable extends RuntimeException {}

    public static void main(String[] args) throws Exception {
        var mapper = new ObjectMapper();
        var fixture = mapper.readTree(Path.of(args[0]).toFile());
        var source = new DriverManagerJdbcDataSource("org.h2.Driver", "jdbc:h2:mem:accountantpricing;DB_CLOSE_DELAY=-1", null, null);
        var runtime = LocalGeneratedServiceRuntime.jsonSnapshots(source, mapper, ignored -> null);
        var generated = runtime.getGeneratedServiceRuntime();
        var services = DefaultServiceContainer.getInstance();
        generated.register(services, new SimpleChooseAccountantQuotes());
        generated.register(services, new SimpleChooseAccountantRate());
        generated.register(services, new SimplePlanAccountantQuoteRefresh());
        generated.register(services, new SimplePrepareAccountantRate());
        try (var writer = Files.newBufferedWriter(Path.of(args[1]))) {
            for (var checkpoint : fixture.get("checkpoints")) {
                var input = checkpoint.path("action");
                var quotes = new ArrayList<String>();
                var updates = new ArrayList<List<String>>();
                Function<String, List<Price>> wallet = quote -> {
                    quotes.add(quote);
                    if (quote.equals(input.path("failingQuote").asText(null))) throw new QuoteUnavailable();
                    var batch = new ArrayList<Price>();
                    for (var row : input.path("prices").path(quote)) {
                        var sell = row.path("sell").asText(null);
                        batch.add(new Price(row.path("base").asText(), sell == null ? null : new BigDecimal(sell)));
                    }
                    return batch;
                };
                String result = "DONE";
                try {
                    refresh(runtime, input.get("tradeQuote").asText(), input.get("withdrawQuote").asText(), wallet,
                            rate -> updates.add(List.of(rate.base(), rate.quote(), rate.value().stripTrailingZeros().toPlainString())));
                } catch (QuoteUnavailable unavailable) {
                    result = "SOURCE_UNAVAILABLE";
                }
                writer.write(mapper.writeValueAsString(Map.of("id", checkpoint.get("id").asText(), "result", result,
                        "reply", Map.of("quotes", quotes, "updates", updates))));
                writer.newLine();
            }
        }
    }

    static void refresh(LocalGeneratedServiceRuntime runtime, String tradeQuote, String withdrawQuote,
                        Function<String, List<Price>> wallet, Consumer<Rate> writer) {
        var settings = new AccountantQuoteSettings();
        settings.setTradeQuote(tradeQuote);
        settings.setWithdrawQuote(withdrawQuote);
        var plan = new PlanAccountantQuoteRefreshRequest();
        plan.setAccountantQuoteSettings(settings);
        runtime.executeGeneratedService("planAccountantQuoteRefresh", plan);
        var quotes = Boolean.TRUE.equals(settings.getRefreshWithdrawQuote()) ? List.of(tradeQuote, withdrawQuote) : List.of(tradeQuote);
        for (String quote : quotes) {
            for (Price price : wallet.apply(quote)) {
                var rate = new AccountantSellRate();
                rate.setSellPrice(price.sell());
                var request = new PrepareAccountantRateRequest();
                request.setAccountantSellRate(rate);
                runtime.executeGeneratedService("prepareAccountantRate", request);
                writer.accept(new Rate(price.base(), quote, rate.getEffectiveRate()));
            }
        }
    }
}
