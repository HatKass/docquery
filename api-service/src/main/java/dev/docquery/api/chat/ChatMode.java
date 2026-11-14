package dev.docquery.api.chat;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Which kind of chat model answers questions. With {@code CHAT_PROVIDER=stub} no AI model is connected:
 * answers are simulated by {@link ExtractiveAnswers}, and its "not found" reply only means no source
 * sentence shared enough words with the question. That must never pass for a retrieval failure, so the
 * chat UI shows a test-mode banner ({@code answersSimulated} in {@code /api/me/quotas}) and the service says
 * so in a warning once startup is complete.
 */
@Component
public class ChatMode {

	static final String STUB = "stub";

	private static final Logger log = LoggerFactory.getLogger(ChatMode.class);

	private final String provider;

	private final String model;

	ChatMode(@Value("${spring.ai.model.chat}") String provider, @Value("${docquery.chat.model}") String model) {
		this.provider = provider;
		this.model = model;
	}

	/** Whether answers come from the deterministic stub instead of a language model. */
	public boolean simulated() {
		return STUB.equalsIgnoreCase(this.provider);
	}

	@EventListener(ApplicationReadyEvent.class)
	void report() {
		if (simulated()) {
			log.warn("TEST MODE: CHAT_PROVIDER=stub. Answers are simulated; no AI model is connected. A \"not "
					+ "found\" reply means no source sentence shared two words with the question, not that "
					+ "retrieval failed. Set CHAT_PROVIDER=ollama or anthropic for real answers.");
		}
		else {
			log.info("Chat model: {} ({})", this.model, this.provider);
		}
	}

}
