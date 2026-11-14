package dev.docquery.api.usage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;

import dev.docquery.api.common.error.ApiException;
import dev.docquery.api.support.ApiIntegrationTest;

/**
 * The platform-wide daily spending cap against the real ledger tables. Each instance here runs on a day
 * far in the future, so the usage of the rest of the suite (same database) never counts, and this
 * test's rows are removed afterwards.
 */
class SpendingCapTests extends ApiIntegrationTest {

	/** Noon UTC on the cap's "today": the reset is 12 hours away. */
	static final Instant NOW = Instant.parse("2099-03-01T12:00:00Z");

	static final OffsetDateTime TODAY = OffsetDateTime.of(2099, 3, 1, 9, 0, 0, 0, ZoneOffset.UTC);

	/** $1 / $5 per 1M tokens: 10,000 input tokens cost exactly the $0.01 cap. */
	static final PriceTable PRICES = PriceTable.parse("claude-haiku-5-5=1/5;nomic-embed-text=0/0");

	@Autowired
	JdbcClient jdbc;

	@AfterEach
	void removeUsage() {
		this.jdbc.sql("DELETE FROM chat_usage WHERE created_at >= :d").param("d", TODAY.minusDays(2)).update();
		this.jdbc.sql("DELETE FROM embedding_usage WHERE created_at >= :d").param("d", TODAY.minusDays(2)).update();
	}

	@Test
	void questionsAreAllowedBelowTheCap() {
		recordChat("claude-haiku-5-5", 9_000, 0, TODAY);

		SpendingCap cap = cap("0.01");

		assertThatCode(cap::requireBudget).doesNotThrowAnyException();
		assertThat(cap.status()).satisfies(status -> {
			assertThat(status.spentToday()).isEqualByComparingTo("0.009");
			assertThat(status.limit()).isEqualByComparingTo("0.01");
			assertThat(status.reached()).isFalse();
			assertThat(status.resetsAt()).isEqualTo(Instant.parse("2099-03-02T00:00:00Z"));
		});
	}

	@Test
	void reachingTheCapPausesQuestionsUntilMidnightUtcWithAFriendlyMessage() {
		recordChat("claude-haiku-5-5", 8_000, 400, TODAY);

		SpendingCap cap = cap("0.01");

		assertThatThrownBy(cap::requireBudget).isInstanceOfSatisfying(ApiException.class, ex -> {
			assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
			assertThat(ex.getBody().getType().toString()).isEqualTo("urn:docquery:problem:daily-spend-cap-reached");
			assertThat(ex.getBody().getDetail()).contains("AI budget for today").contains("in 12 h");
			assertThat(ex.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isEqualTo("43200");
		});
		assertThat(cap.status().reached()).isTrue();
	}

	@Test
	void embeddingSpendCountsToo() {
		recordChat("claude-haiku-5-5", 5_000, 0, TODAY);
		recordEmbedding("claude-haiku-5-5", 5_000, TODAY);

		assertThat(cap("0.01").status().reached()).isTrue();
	}

	@Test
	void aDatedModelIdIsPricedLikeItsConfiguredName() {
		recordChat("claude-haiku-5-5-20261001", 10_000, 0, TODAY);

		assertThat(cap("0.01").status().reached()).isTrue();
	}

	@Test
	void usageOfAnUnpricedModelIsChargedAtTheChatModelsPriceNotAsFree() {
		recordChat("some-unpriced-model", 10_000, 0, TODAY);

		assertThat(cap("0.01").status().reached()).isTrue();
	}

	@Test
	void yesterdaysSpendDoesNotCount() {
		recordChat("claude-haiku-5-5", 1_000_000, 0, TODAY.minusDays(1));

		assertThat(cap("0.01").status().spentToday()).isEqualByComparingTo("0");
	}

	@Test
	void zeroMeansNoCap() {
		recordChat("claude-haiku-5-5", 1_000_000, 0, TODAY);

		SpendingCap cap = cap("0");

		assertThatCode(cap::requireBudget).doesNotThrowAnyException();
		assertThat(cap.status().limit()).isNull();
		assertThat(cap.status().reached()).isFalse();
	}

	@Test
	void aCloudChatModelWithoutAPriceFailsStartup() {
		assertThatThrownBy(() -> cap("0.05", "anthropic", "claude-unknown-model"))
			.isInstanceOf(IllegalStateException.class)
			.hasMessageContaining("USAGE_PRICES");
		// Local models and the stub are free; without a cap nothing needs a price.
		assertThatCode(() -> cap("0.05", "ollama", "some-local-model")).doesNotThrowAnyException();
		assertThatCode(() -> cap("0", "anthropic", "claude-unknown-model")).doesNotThrowAnyException();
	}

	private SpendingCap cap(String limit) {
		return cap(limit, "anthropic", "claude-haiku-5-5");
	}

	private SpendingCap cap(String limit, String provider, String model) {
		UsageProperties properties = new UsageProperties(new UsageProperties.Quotas(3, 50, 20, 100), "",
				new BigDecimal(limit));
		return new SpendingCap(this.jdbc, PRICES, properties, provider, model, Clock.fixed(NOW, ZoneOffset.UTC));
	}

	private void recordChat(String model, int prompt, int completion, OffsetDateTime at) {
		this.jdbc.sql("""
				INSERT INTO chat_usage (message_id, workspace_id, user_id, model, prompt_tokens, completion_tokens, estimated, created_at)
				VALUES (:id, :ws, NULL, :model, :prompt, :completion, false, :at)
				""")
			.param("id", UUID.randomUUID())
			.param("ws", UUID.randomUUID())
			.param("model", model)
			.param("prompt", prompt)
			.param("completion", completion)
			.param("at", at)
			.update();
	}

	private void recordEmbedding(String model, int tokens, OffsetDateTime at) {
		this.jdbc.sql("""
				INSERT INTO embedding_usage (workspace_id, document_id, model, input_tokens, estimated, request_count, created_at)
				VALUES (:ws, :doc, :model, :tokens, false, 1, :at)
				""")
			.param("ws", UUID.randomUUID())
			.param("doc", UUID.randomUUID())
			.param("model", model)
			.param("tokens", tokens)
			.param("at", at)
			.update();
	}

}
