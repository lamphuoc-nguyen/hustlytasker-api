package xyz.hustlytasker.common.fx;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumMap;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Same feeds HustlyTasker used (free, no key, daily updates): open.er-api.com, then the jsDelivr-mirrored currency-api.
 * Each answers "units of X per 1 USD"; VND per unit of X is {@code USD→VND / USD→X}. The table is cached for
 * {@code app.fx.cache-minutes}; a failed refresh keeps serving the last good table, and with none yet the built-in
 * {@link BillingCurrency#fallbackVnd()} values. Nothing is sent to the feeds but a plain GET.
 */
@Slf4j
@Service
public class LiveFxRateService implements FxRateService {

    /** A USD→VND rate outside this band is a feed error, not a market move (HustlyTasker's sanity check, widened). */
    private static final BigDecimal MIN_USD_VND = new BigDecimal("15000");
    private static final BigDecimal MAX_USD_VND = new BigDecimal("50000");

    private final RestClient restClient;
    private final boolean live;
    private final Duration cacheFor;
    private final Clock clock;

    private volatile FxRates cached;

    public LiveFxRateService(
            @Value("${app.fx.live:true}") boolean live,
            @Value("${app.fx.cache-minutes:30}") long cacheMinutes,
            Clock clock
    ) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(3));
        factory.setReadTimeout(Duration.ofSeconds(4));
        this.restClient = RestClient.builder().requestFactory(factory).build();
        this.live = live;
        this.cacheFor = Duration.ofMinutes(cacheMinutes);
        this.clock = clock;
    }

    @Override
    public FxRates current() {
        FxRates snapshot = cached;
        Instant now = clock.instant();
        if (snapshot != null && (snapshot.live() || !live) && snapshot.asOf().plus(cacheFor).isAfter(now)) {
            return snapshot;
        }
        synchronized (this) {
            snapshot = cached;
            if (snapshot != null && (snapshot.live() || !live) && snapshot.asOf().plus(cacheFor).isAfter(now)) {
                return snapshot;
            }
            FxRates fresh = live ? fetch(now) : null;
            if (fresh != null) {
                cached = fresh;
            } else if (snapshot != null && snapshot.live()) {
                // Feeds down: keep the last good live table rather than dropping to the fallback.
                return snapshot;
            } else {
                // Retry the feeds after a short pause, not on every request.
                cached = fallback(now.minus(cacheFor).plus(Duration.ofMinutes(2)));
            }
            return cached;
        }
    }

    private FxRates fetch(Instant now) {
        for (Supplier<Map<String, BigDecimal>> source : java.util.List.<Supplier<Map<String, BigDecimal>>>of(this::fromErApi, this::fromCurrencyApi)) {
            try {
                Map<String, BigDecimal> perUsd = source.get();
                FxRates rates = toVndTable(perUsd, now);
                if (rates != null) {
                    return rates;
                }
            } catch (RuntimeException e) {
                log.warn("[FX] rate source failed: {}", e.getMessage());
            }
        }
        log.warn("[FX] every rate source failed — using the built-in fallback table");
        return null;
    }

    private static FxRates toVndTable(Map<String, BigDecimal> perUsd, Instant now) {
        if (perUsd == null) {
            return null;
        }
        BigDecimal usdVnd = perUsd.get("VND");
        if (usdVnd == null || usdVnd.compareTo(MIN_USD_VND) < 0 || usdVnd.compareTo(MAX_USD_VND) > 0) {
            return null;
        }
        Map<BillingCurrency, BigDecimal> table = new EnumMap<>(BillingCurrency.class);
        for (BillingCurrency currency : BillingCurrency.values()) {
            if (currency == BillingCurrency.VND) {
                table.put(currency, BigDecimal.ONE);
                continue;
            }
            BigDecimal unitsPerUsd = currency == BillingCurrency.USD ? BigDecimal.ONE : perUsd.get(currency.name());
            if (unitsPerUsd == null || unitsPerUsd.signum() <= 0) {
                continue; // that one currency keeps its fallback (FxRates.vnd)
            }
            table.put(currency, usdVnd.divide(unitsPerUsd, 2, RoundingMode.HALF_UP));
        }
        return new FxRates(table, now, true);
    }

    private static FxRates fallback(Instant asOf) {
        Map<BillingCurrency, BigDecimal> table = new EnumMap<>(BillingCurrency.class);
        for (BillingCurrency currency : BillingCurrency.values()) {
            table.put(currency, currency.fallbackVnd());
        }
        return new FxRates(table, asOf, false);
    }

    /** {"result":"success","rates":{"VND":26300.5,"AUD":1.52,...}} */
    private Map<String, BigDecimal> fromErApi() {
        Map<String, Object> body = restClient.get()
                .uri("https://open.er-api.com/v6/latest/USD")
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
        return body == null ? null : numbers(body.get("rates"), false);
    }

    /** {"date":"…","usd":{"vnd":26300.5,"aud":1.52,...}} */
    private Map<String, BigDecimal> fromCurrencyApi() {
        Map<String, Object> body = restClient.get()
                .uri("https://cdn.jsdelivr.net/npm/@fawazahmed0/currency-api@latest/v1/currencies/usd.json")
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
        return body == null ? null : numbers(body.get("usd"), true);
    }

    private static Map<String, BigDecimal> numbers(Object node, boolean upperCaseKeys) {
        if (!(node instanceof Map<?, ?> map)) {
            return null;
        }
        Map<String, BigDecimal> out = new java.util.HashMap<>();
        map.forEach((k, v) -> {
            if (v instanceof Number n) {
                String key = upperCaseKeys ? String.valueOf(k).toUpperCase(java.util.Locale.ROOT) : String.valueOf(k);
                out.put(key, new BigDecimal(n.toString()));
            }
        });
        return out;
    }
}
