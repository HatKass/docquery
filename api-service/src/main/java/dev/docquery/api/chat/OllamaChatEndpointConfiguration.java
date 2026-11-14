package dev.docquery.api.chat;

import io.micrometer.observation.ObservationRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.model.ollama.autoconfigure.OllamaChatProperties;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.ollama.OllamaChatModel;
import org.springframework.ai.ollama.api.OllamaApi;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;
import org.springframework.web.reactive.function.client.WebClient;

/**
 * {@code CHAT_PROVIDER=ollama} with {@code OLLAMA_CHAT_BASE_URL} set: the chat model runs on a different
 * Ollama than the query embeddings ({@code OLLAMA_BASE_URL}). The production trial uses it to answer
 * with the Ollama installed natively on the host (its GPU and models, {@code http://host.docker.internal:11434})
 * while embeddings stay in the stack's own Ollama container, the one the ingestion worker indexed with.
 * <p>
 * Same model and options as Spring AI's auto-configured Ollama chat model ({@code spring.ai.ollama.chat.*}),
 * which backs off because this bean exists. Without {@code OLLAMA_CHAT_BASE_URL} nothing changes.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnExpression("'${spring.ai.model.chat:}' == 'ollama' and '${docquery.chat.ollama-base-url:}' != ''")
class OllamaChatEndpointConfiguration {

	private static final Logger log = LoggerFactory.getLogger(OllamaChatEndpointConfiguration.class);

	@Bean
	OllamaChatModel separateOllamaChatModel(@Value("${docquery.chat.ollama-base-url}") String baseUrl,
			OllamaChatProperties properties, ObjectProvider<ToolCallingManager> toolCallingManager,
			ObjectProvider<ObservationRegistry> observations, ObjectProvider<RestClient.Builder> restClients,
			ObjectProvider<WebClient.Builder> webClients) {
		log.info("Chat model {} on the Ollama at {} (query embeddings use spring.ai.ollama.base-url)",
				properties.getModel(), baseUrl);
		OllamaApi api = OllamaApi.builder()
			.baseUrl(baseUrl)
			.restClientBuilder(restClients.getIfAvailable(RestClient::builder))
			.webClientBuilder(webClients.getIfAvailable(WebClient::builder))
			.build();
		OllamaChatModel.Builder builder = OllamaChatModel.builder()
			.ollamaApi(api)
			.options(properties.toOptions())
			.observationRegistry(observations.getIfUnique(() -> ObservationRegistry.NOOP));
		toolCallingManager.ifAvailable(builder::toolCallingManager);
		return builder.build();
	}

}
