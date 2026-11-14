package dev.docquery.api.chat;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;

import dev.docquery.api.chat.GroundedPrompt.HistoryMessage;
import dev.docquery.api.retrieval.RetrievedChunk;

/** {@code CHAT_PROVIDER=stub}: the deterministic model the CI end-to-end tests run against. */
class StubChatModelTests {

	private final StubChatConfiguration.ExtractiveChatModel model = new StubChatConfiguration.ExtractiveChatModel(
			"docquery-stub", Duration.ZERO);

	@Test
	void answersWithTheBestMatchingSourceSentenceCitedAndStreamsItInPieces() {
		Prompt prompt = GroundedPrompt.build("How long is customer data kept after a contract ends?",
				List.of(source("Office plants are watered on Mondays."),
						source("Customer data is kept for 90 days after the contract ends. Then it is deleted.")),
				List.of());

		List<ChatResponse> responses = this.model.stream(prompt).collectList().block();

		String answer = String.join("", responses.stream().map(r -> r.getResult().getOutput().getText()).toList());
		assertThat(answer).isEqualTo("Customer data is kept for 90 days after the contract ends [2].");
		assertThat(responses).hasSizeGreaterThan(5);
		assertThat(responses.getLast().getMetadata().getUsage().getPromptTokens()).isPositive();
		assertThat(responses.getLast().getMetadata().getModel()).isEqualTo("docquery-stub");
	}

	@Test
	void declinesWhenNoSourceMatches() {
		Prompt prompt = GroundedPrompt.build("What is the boiling point of liquid nitrogen?",
				List.of(source("Office plants are watered on Mondays.")), List.of());

		String answer = String.join("", this.model.stream(prompt)
			.map(r -> r.getResult().getOutput().getText())
			.collectList()
			.block());

		assertThat(answer).isEqualTo(GroundedPrompt.NOT_FOUND_ANSWER);
	}

	@Test
	void queryRewritingKeepsTheQuestion() {
		QueryRewriter rewriter = new QueryRewriter(this.model);

		QueryRewriter.Rewrite rewrite = rewriter.rewrite("And for suppliers?",
				List.of(new HistoryMessage(true, "How long is customer data kept?")));

		assertThat(rewrite.query()).isEqualTo("And for suppliers?");
		// No temperature configured (like current Claude models): the rewrite must not send one either.
		assertThat(rewriter.prompt("q", List.of(new HistoryMessage(true, "x"))).getOptions().getTemperature()).isNull();
	}

	private static RetrievedChunk source(String content) {
		return new RetrievedChunk(UUID.randomUUID(), UUID.randomUUID(), "policy.md", "text/markdown", null, 0, content,
				0.8, 1, 1, 0.5);
	}

}
