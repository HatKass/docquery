package dev.docquery.api.usage;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import dev.docquery.api.common.error.ApiException;
import dev.docquery.api.usage.UsageDtos.SpendStatus;

/**
 * Platform-wide daily spending cap (cost safety for a public demo). Before a question reaches the chat
 * model, today's estimated spend (UTC day, every workspace, chat and embeddings, priced with
 * {@link PriceTable}) is compared with {@code docquery.usage.daily-spend-limit-usd}; once it is reached,
 * questions are refused with 503 until midnight UTC.
 * <p>
 * The check happens before each question, so the cap can be exceeded by at most the answers that were
 * already streaming when it was reached (a fraction of a cent each with a small model). It is an
 * estimate from recorded tokens; the provider's own spend limit and prepaid credits stay the hard
 * backstop (docs/deployment.md, "Costs").
 */
@Service
public class SpendingCap {

	private static final Logger log = LoggerFactory.getLogger(SpendingCap.class);

	/** Providers that are billed per token. Local models (Ollama) and the stub cost nothing. */
	static final Set<String> PAID_PROVIDERS = Set.of("openai", "anthropic");

	private final JdbcClient jdbc;

	private final PriceTable prices;

	private final BigDecimal limit;

	/** Priced in place of models without a configured price, so unknown usage still counts. */
	private final String fallbackModel;

	private final Clock clock;

	@Autowired
	SpendingCap(JdbcClient jdbc, PriceTable prices, UsageProperties properties,
			@Value("${spring.ai.model.chat:ollama}") String chatProvider, @Value("${docquery.chat.model}") String chatModel) {
		this(jdbc, prices, properties, chatProvider, chatModel, Clock.systemUTC());
	}

	SpendingCap(JdbcClient jdbc, PriceTable prices, UsageProperties properties, String chatProvider, String chatModel,
			Clock clock) {
		this.jdbc = jdbc;
		this.prices = prices;
		this.limit = properties.dailySpendLimitUsd();
		this.fallbackModel = chatModel;
		this.clock = clock;
		if (enabled() && PAID_PROVIDERS.contains(chatProvider) && prices.find(chatModel).isEmpty()) {
			// Without a price, cloud answers would be "unpriced" and never count towards the cap.
			throw new IllegalStateException("The daily spending cap (DAILY_SPEND_LIMIT_USD=" + this.limit
					+ ") needs a price for the chat model '" + chatModel + "': add it to USAGE_PRICES "
					+ "(model=input/output USD per 1M tokens).");
		}
		log.info("Daily spending cap: {}", enabled() ? "USD " + this.limit.toPlainString() + " per UTC day" : "off");
	}

	public boolean enabled() {
		return this.limit.signum() > 0;
	}

	/** Throws 503 (with Retry-After) when today's estimated spend has reached the cap. */
	public void requireBudget() {
		if (!enabled()) {
			return;
		}
		BigDecimal spent = spentToday();
		if (spent.compareTo(this.limit) >= 0) {
			Instant reset = nextReset();
			Duration wait = Duration.between(this.clock.instant(), reset);
			log.info("Question refused: today's estimated spend USD {} reached the cap of USD {}", spent.toPlainString(),
					this.limit.toPlainString());
			ApiException ex = new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "daily-spend-cap-reached",
					"Daily AI budget used up",
					"This demo has used up its AI budget for today, so questions are paused. They will work again "
							+ "after midnight UTC (in " + QuotaService.humanize(wait) + "). Your documents and "
							+ "conversations are still available.");
			ex.getBody().setProperty("resetsAt", reset.toString());
			ex.getHeaders().set(HttpHeaders.RETRY_AFTER, Long.toString(Math.max(1, wait.toSeconds())));
			throw ex;
		}
	}

	/** For the UI: whether questions are paused, and (for admins) how much was spent. */
	public SpendStatus status() {
		BigDecimal spent = spentToday();
		return new SpendStatus(spent, enabled() ? this.limit : null, enabled() && spent.compareTo(this.limit) >= 0,
				nextReset());
	}

	/** Estimated USD spent today (UTC), every workspace, deleted ones included. */
	public BigDecimal spentToday() {
		OffsetDateTime since = today().atStartOfDay().atOffset(ZoneOffset.UTC);
		List<ModelTokens> rows = this.jdbc.sql("""
				SELECT model, sum(prompt_tokens)::bigint AS input_tokens, sum(completion_tokens)::bigint AS output_tokens
				  FROM chat_usage WHERE created_at >= :since GROUP BY model
				UNION ALL
				SELECT model, sum(input_tokens)::bigint, 0 FROM embedding_usage WHERE created_at >= :since GROUP BY model
				""")
			.param("since", since)
			.query((rs, i) -> new ModelTokens(rs.getString("model"), rs.getLong("input_tokens"),
					rs.getLong("output_tokens")))
			.list();
		BigDecimal total = BigDecimal.ZERO;
		for (ModelTokens row : rows) {
			BigDecimal cost = this.prices.cost(row.model(), row.inputTokens(), row.outputTokens())
				.or(() -> this.prices.cost(this.fallbackModel, row.inputTokens(), row.outputTokens()))
				.orElse(BigDecimal.ZERO);
			total = total.add(cost);
		}
		return total;
	}

	LocalDate today() {
		return LocalDate.now(this.clock.withZone(ZoneOffset.UTC));
	}

	Instant nextReset() {
		return today().plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant();
	}

	private record ModelTokens(String model, long inputTokens, long outputTokens) {
	}

}
