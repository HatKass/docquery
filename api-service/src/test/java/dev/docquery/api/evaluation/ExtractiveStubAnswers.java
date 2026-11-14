package dev.docquery.api.evaluation;

import java.util.List;

import org.springframework.ai.chat.prompt.Prompt;

import dev.docquery.api.chat.ExtractiveAnswers;

/**
 * The CI evaluation's chat model answers: the same extractive logic as the production stub provider
 * ({@code CHAT_PROVIDER=stub}), so the evaluation and the CI end-to-end tests agree.
 */
final class ExtractiveStubAnswers {

	private ExtractiveStubAnswers() {
	}

	static List<String> reply(Prompt prompt) {
		return ExtractiveAnswers.reply(prompt);
	}

}
