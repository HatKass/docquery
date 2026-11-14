package dev.docquery.api.chat;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.model.ollama.autoconfigure.OllamaApiAutoConfiguration;
import org.springframework.ai.model.ollama.autoconfigure.OllamaChatAutoConfiguration;
import org.springframework.ai.model.tool.autoconfigure.ToolCallingAutoConfiguration;
import org.springframework.ai.ollama.OllamaChatModel;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/**
 * {@code OLLAMA_CHAT_BASE_URL}: chat goes to that Ollama, query embeddings stay on
 * {@code spring.ai.ollama.base-url}. Two fake Ollama servers record which one each request reaches.
 */
class OllamaChatEndpointConfigurationTests {

	private static final String CHAT_REPLY = """
			{"model":"llama3.2:3b","created_at":"2026-11-14T12:00:00Z",
			 "message":{"role":"assistant","content":"Three years [1]."},
			 "done":true,"done_reason":"stop","prompt_eval_count":12,"eval_count":4}""";

	private final List<String> chatServerRequests = new CopyOnWriteArrayList<>();

	private final List<String> embeddingServerRequests = new CopyOnWriteArrayList<>();

	private HttpServer chatServer;

	private HttpServer embeddingServer;

	private final ApplicationContextRunner runner = new ApplicationContextRunner()
		.withConfiguration(AutoConfigurations.of(OllamaApiAutoConfiguration.class, OllamaChatAutoConfiguration.class,
				ToolCallingAutoConfiguration.class))
		.withUserConfiguration(OllamaChatEndpointConfiguration.class)
		.withPropertyValues("spring.ai.model.chat=ollama", "spring.ai.ollama.chat.model=llama3.2:3b",
				"spring.ai.ollama.init.pull-model-strategy=never");

	@BeforeEach
	void startServers() throws IOException {
		this.chatServer = fakeOllama(this.chatServerRequests);
		this.embeddingServer = fakeOllama(this.embeddingServerRequests);
	}

	@AfterEach
	void stopServers() {
		this.chatServer.stop(0);
		this.embeddingServer.stop(0);
	}

	@Test
	void chatGoesToTheSeparateOllamaWhenOneIsConfigured() {
		this.runner
			.withPropertyValues("spring.ai.ollama.base-url=" + url(this.embeddingServer),
					"docquery.chat.ollama-base-url=" + url(this.chatServer))
			.run(context -> {
				assertThat(context).hasSingleBean(OllamaChatModel.class);
				String answer = context.getBean(ChatModel.class).call("How many years of experience?");

				assertThat(answer).isEqualTo("Three years [1].");
				assertThat(this.chatServerRequests).containsExactly("POST /api/chat");
				assertThat(this.embeddingServerRequests).isEmpty();
			});
	}

	@Test
	void withoutASeparateUrlTheAutoConfiguredModelUsesTheSharedOllama() {
		this.runner
			.withPropertyValues("spring.ai.ollama.base-url=" + url(this.embeddingServer), "docquery.chat.ollama-base-url=")
			.run(context -> {
				assertThat(context).doesNotHaveBean(OllamaChatEndpointConfiguration.class);
				context.getBean(ChatModel.class).call("Hello?");

				assertThat(this.embeddingServerRequests).containsExactly("POST /api/chat");
				assertThat(this.chatServerRequests).isEmpty();
			});
	}

	@Test
	void otherChatProvidersIgnoreTheSetting() {
		new ApplicationContextRunner().withUserConfiguration(OllamaChatEndpointConfiguration.class)
			.withPropertyValues("spring.ai.model.chat=anthropic", "docquery.chat.ollama-base-url=" + url(this.chatServer))
			.run(context -> assertThat(context).doesNotHaveBean(OllamaChatEndpointConfiguration.class)
				.doesNotHaveBean(OllamaChatModel.class));
	}

	private static HttpServer fakeOllama(List<String> requests) throws IOException {
		HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/", exchange -> {
			requests.add(exchange.getRequestMethod() + " " + exchange.getRequestURI().getPath());
			exchange.getRequestBody().readAllBytes();
			byte[] body = CHAT_REPLY.replace("\n", "").getBytes(StandardCharsets.UTF_8);
			exchange.getResponseHeaders().add("Content-Type", "application/json");
			exchange.sendResponseHeaders(200, body.length);
			exchange.getResponseBody().write(body);
			exchange.close();
		});
		server.start();
		return server;
	}

	private static String url(HttpServer server) {
		return "http://127.0.0.1:" + server.getAddress().getPort();
	}

}
