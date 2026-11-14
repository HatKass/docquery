package dev.docquery.api.chat;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import reactor.core.publisher.Flux;

/**
 * {@code CHAT_PROVIDER=stub}: a deterministic, offline chat model without any AI ({@link ExtractiveAnswers}
 * quotes the best-matching source sentence, cited). It lets the Playwright end-to-end suite run in CI
 * through the real stack (retrieval, streaming, citations, storage) without a model or an API key, and it
 * costs nothing. Answers are not real answers: never use it for a demo people judge the product by.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "spring.ai.model.chat", havingValue = "stub")
class StubChatConfiguration {

	private static final Logger log = LoggerFactory.getLogger(StubChatConfiguration.class);

	@Bean
	ChatModel extractiveStubChatModel(@Value("${docquery.chat.model}") String model,
			@Value("${docquery.chat.stub-delay:20ms}") Duration delay) {
		log.warn("CHAT_PROVIDER=stub: answers are extracted from the sources by a deterministic stub, not by a "
				+ "language model (for tests and offline demos only).");
		return new ExtractiveChatModel(model, delay);
	}

	/** Streams the extractive answer word by word, like a model would; reports estimated usage. */
	static final class ExtractiveChatModel implements ChatModel {

		private static final Pattern LAST_QUESTION = Pattern.compile("Last question: (.*)");

		private static final Pattern PIECE = Pattern.compile("\\S+\\s*|\\s+");

		private final String model;

		private final Duration delay;

		ExtractiveChatModel(String model, Duration delay) {
			this.model = model;
			this.delay = delay;
		}

		@Override
		public ChatOptions getDefaultOptions() {
			return ChatOptions.builder().model(this.model).maxTokens(1024).build();
		}

		/** Query rewriting: the last question, unchanged (the stub resolves no references). */
		@Override
		public ChatResponse call(Prompt prompt) {
			String text = prompt.getUserMessage().getText();
			Matcher matcher = LAST_QUESTION.matcher(text);
			String question = matcher.find() ? matcher.group(1).strip() : "";
			return response(question, usage(prompt, question));
		}

		@Override
		public Flux<ChatResponse> stream(Prompt prompt) {
			String answer = String.join("", ExtractiveAnswers.reply(prompt));
			List<String> pieces = new ArrayList<>();
			Matcher matcher = PIECE.matcher(answer);
			while (matcher.find()) {
				pieces.add(matcher.group());
			}
			DefaultUsage usage = usage(prompt, answer);
			Flux<Integer> indexes = Flux.range(0, pieces.size());
			if (!this.delay.isZero()) {
				indexes = indexes.delayElements(this.delay);
			}
			return indexes.map(i -> response(pieces.get(i), (i == pieces.size() - 1) ? usage : null));
		}

		private ChatResponse response(String text, DefaultUsage usage) {
			ChatResponseMetadata.Builder metadata = ChatResponseMetadata.builder().model(this.model);
			if (usage != null) {
				metadata.usage(usage);
			}
			return new ChatResponse(List.of(new Generation(new AssistantMessage(text))), metadata.build());
		}

		/** About 4 characters per token, so usage reports and cost estimates stay plausible. */
		private static DefaultUsage usage(Prompt prompt, String output) {
			int input = prompt.getInstructions().stream().mapToInt(m -> m.getText().length()).sum();
			return new DefaultUsage(Math.max(1, (input + 3) / 4), Math.max(1, (output.length() + 3) / 4));
		}

	}

}
