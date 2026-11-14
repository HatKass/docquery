package dev.docquery.api.demo;

import java.nio.file.Path;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.stereotype.Component;

import dev.docquery.api.ingestion.OutboxRelay;

/**
 * One-off maintenance command: resets the public demo ({@link DemoReset}), then exits.
 *
 * <pre>
 * docker compose -f deploy/production/compose.yaml --profile tools run --rm demo-reset
 * </pre>
 *
 * The ingestion events of the re-uploaded samples are relayed by this process if it gets the chance,
 * otherwise by the running api-service (outbox), and the worker indexes them.
 */
@Component
@ConditionalOnBooleanProperty("docquery.demo.reset.run")
class DemoResetCommand implements ApplicationRunner {

	private static final Logger log = LoggerFactory.getLogger(DemoResetCommand.class);

	private final DemoReset reset;

	private final OutboxRelay relay;

	private final ConfigurableApplicationContext context;

	private final Path sampleDirectory;

	DemoResetCommand(DemoReset reset, OutboxRelay relay, ConfigurableApplicationContext context,
			@Value("${docquery.demo.reset.sample-dir}") Path sampleDirectory) {
		this.reset = reset;
		this.relay = relay;
		this.context = context;
		this.sampleDirectory = sampleDirectory;
	}

	@Override
	public void run(ApplicationArguments args) {
		DemoReset.Result result = this.reset.reset(this.sampleDirectory);
		this.relay.relayPending();
		log.info("Demo reset finished: {} workspace(s), {} document(s), {} conversation(s) deleted, {} member(s) "
				+ "removed, {} sample(s) uploaded.", result.workspacesDeleted(), result.documentsDeleted(),
				result.conversationsDeleted(), result.membersRemoved(), result.samplesUploaded());
		System.exit(SpringApplication.exit(this.context, () -> 0));
	}

}
