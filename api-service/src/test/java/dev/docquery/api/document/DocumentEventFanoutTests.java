package dev.docquery.api.document;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import javax.sql.DataSource;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

import dev.docquery.api.document.DocumentEventFanout.Message;
import dev.docquery.api.support.ApiIntegrationTest;
import dev.docquery.api.support.SampleFiles;
import dev.docquery.api.support.TestUser;

/**
 * Live updates with several api-service replicas (carry-over note, ADR 0016): a change made through one
 * replica reaches the browsers connected to another. "Replica B" here is a second listener and a second
 * {@link DocumentEventStreams}, on their own database connection, exactly as another process would run
 * them; the changes go through this application ("replica A").
 */
class DocumentEventFanoutTests extends ApiIntegrationTest {

	@Autowired
	DocumentEventFanout fanout;

	@Autowired
	DocumentStatusService statuses;

	@Autowired
	DocumentProperties properties;

	@Autowired
	DocumentRepository documents;

	@Autowired
	JdbcClient jdbc;

	@Autowired
	DataSource dataSource;

	TestUser owner;

	TestUser viewer;

	UUID viewerId;

	UUID workspaceId;

	final List<Message> received = new CopyOnWriteArrayList<>();

	PostgresNotificationListener replicaB;

	@BeforeEach
	void setUp() throws InterruptedException {
		this.owner = TestUser.random("fanout-owner");
		this.viewer = TestUser.random("fanout-viewer");
		this.api.signIn(this.owner);
		this.viewerId = this.api.signIn(this.viewer);
		this.workspaceId = this.api.createWorkspace(this.owner, "Fan-out");
		this.api.addMember(this.owner, this.workspaceId, this.viewer, "VIEWER");
		this.replicaB = this.fanout.newListener(payload -> this.received.add(this.json.readValue(payload, Message.class)));
		assertThat(this.replicaB.awaitListening(Duration.ofSeconds(10))).isTrue();
	}

	@AfterEach
	void tearDown() {
		this.replicaB.close();
	}

	@Test
	void everyCommittedChangeReachesTheOtherReplicaWithTheDocumentAsCommitted() {
		UUID id = this.api.uploadDocument(this.owner, this.workspaceId, "fanout.pdf", SampleFiles.pdf());
		// What the Kafka status consumer does on whichever replica owns the partition.
		this.statuses.transition(id, DocumentStatus.EXTRACTING, null, null, null);
		this.api.delete(this.owner, "/api/workspaces/" + this.workspaceId + "/documents/" + id);

		await().atMost(Duration.ofSeconds(10)).until(() -> ofThisWorkspace().size() >= 3);
		List<Message> messages = ofThisWorkspace();
		assertThat(messages).extracting(Message::kind)
			.containsExactly("document.created", "document.updated", "document.deleted");
		assertThat(messages.get(0).document().filename()).isEqualTo("fanout.pdf");
		assertThat(messages.get(1).document().status()).isEqualTo(DocumentStatus.EXTRACTING);
		assertThat(messages.get(2).documentId()).isEqualTo(id);
		assertThat(messages.get(2).document()).isNull();
	}

	@Test
	void rolledBackChangesAreNeverAnnounced() {
		UUID id = this.api.uploadDocument(this.owner, this.workspaceId, "stays.pdf", SampleFiles.pdf());
		// Not a valid transition: nothing changes, nothing is sent.
		this.statuses.transition(id, DocumentStatus.READY, null, null, null);
		this.statuses.transition(id, DocumentStatus.EXTRACTING, null, null, null);

		await().atMost(Duration.ofSeconds(10)).until(() -> ofThisWorkspace().size() >= 2);
		assertThat(ofThisWorkspace()).extracting(Message::kind).containsExactly("document.created", "document.updated");
	}

	@Test
	void revokedAccessClosesTheStreamsOnTheOtherReplicaToo() {
		DocumentEventStreams streamsB = new DocumentEventStreams(this.properties, this.documents);
		DocumentEventFanout fanoutB = new DocumentEventFanout(this.jdbc, this.json, this.dataSource, streamsB);
		fanoutB.start();
		try {
			streamsB.open(this.workspaceId, this.viewerId);
			assertThat(streamsB.subscriberCount(this.workspaceId)).isEqualTo(1);

			this.api.delete(this.owner, "/api/workspaces/" + this.workspaceId + "/members/" + this.viewerId);

			await().atMost(Duration.ofSeconds(10)).until(() -> streamsB.subscriberCount(this.workspaceId) == 0);
		}
		finally {
			fanoutB.stop();
			streamsB.stopHeartbeat();
		}
	}

	@Test
	void deletingTheWorkspaceClosesEveryStreamOnTheOtherReplica() {
		DocumentEventStreams streamsB = new DocumentEventStreams(this.properties, this.documents);
		DocumentEventFanout fanoutB = new DocumentEventFanout(this.jdbc, this.json, this.dataSource, streamsB);
		fanoutB.start();
		try {
			UUID ownerId = this.api.signIn(this.owner);
			streamsB.open(this.workspaceId, ownerId);
			streamsB.open(this.workspaceId, this.viewerId);

			this.api.delete(this.owner, "/api/workspaces/" + this.workspaceId);

			await().atMost(Duration.ofSeconds(10)).until(() -> streamsB.subscriberCount(this.workspaceId) == 0);
		}
		finally {
			fanoutB.stop();
			streamsB.stopHeartbeat();
		}
	}

	private List<Message> ofThisWorkspace() {
		return this.received.stream().filter(m -> this.workspaceId.equals(m.workspaceId())).toList();
	}

}
