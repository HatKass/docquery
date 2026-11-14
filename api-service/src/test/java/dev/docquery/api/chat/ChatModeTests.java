package dev.docquery.api.chat;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/** Test mode must be impossible to miss: flagged to the UI and logged at startup. */
@ExtendWith(OutputCaptureExtension.class)
class ChatModeTests {

	@Test
	void theStubProviderMeansAnswersAreSimulatedAndSaysSoAtStartup(CapturedOutput output) {
		ChatMode mode = new ChatMode("stub", "docquery-stub");

		mode.report();

		assertThat(mode.simulated()).isTrue();
		assertThat(output).contains("TEST MODE: CHAT_PROVIDER=stub. Answers are simulated; no AI model is connected.")
			.contains("not that retrieval failed");
	}

	@Test
	void realProvidersAreNotTestModeAndTheModelIsLogged(CapturedOutput output) {
		for (String provider : new String[] { "ollama", "anthropic", "openai" }) {
			assertThat(new ChatMode(provider, "m").simulated()).as(provider).isFalse();
		}

		new ChatMode("ollama", "llama3.2:3b").report();

		assertThat(output).contains("Chat model: llama3.2:3b (ollama)").doesNotContain("TEST MODE");
	}

}
