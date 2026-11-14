package dev.docquery.api.document;

import java.util.UUID;

import javax.sql.DataSource;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import dev.docquery.api.document.DocumentDtos.DocumentResponse;
import dev.docquery.api.workspace.WorkspaceEvents;

/**
 * Delivers live document updates to the browsers connected to <em>every</em> api-service replica, not
 * only to the replica that made the change (ADR 0016).
 * <p>
 * Each change is announced with PostgreSQL {@code NOTIFY} inside the transaction that made it, so it is
 * sent exactly when the transaction commits and never for a rollback. Every replica {@code LISTEN}s and
 * hands the notification, which carries the document's state as committed, to its own
 * {@link DocumentEventStreams}, which pushes it to the subscribers of that workspace. The same path carries "member removed" and
 * "workspace deleted", so revoked access closes streams on all replicas.
 * <p>
 * This covers changes from the REST API and from the Kafka status consumer alike (one consumer group
 * applies each status event once, on whichever replica owns the partition).
 */
@Component
class DocumentEventFanout implements SmartLifecycle {

	private static final Logger log = LoggerFactory.getLogger(DocumentEventFanout.class);

	static final String CHANNEL = "docquery_document_events";

	static final String MEMBER_REMOVED = "member.removed";

	static final String WORKSPACE_DELETED = "workspace.deleted";

	/** NOTIFY payloads must stay below 8000 bytes; a document's metadata is far smaller in practice. */
	static final int MAX_PAYLOAD_BYTES = 7900;

	/**
	 * What a notification carries: ids, and the document's metadata as committed (the same body the REST
	 * API returns, never file content). {@code document} is {@code null} for deletions and, should it ever
	 * exceed the payload limit, then receivers read the document themselves.
	 */
	record Message(String kind, UUID workspaceId, UUID documentId, UUID userId, DocumentResponse document) {
	}

	private final JdbcClient jdbc;

	private final JsonMapper json;

	private final DataSource dataSource;

	private final DocumentEventStreams streams;

	private PostgresNotificationListener listener;

	DocumentEventFanout(JdbcClient jdbc, JsonMapper json, DataSource dataSource, DocumentEventStreams streams) {
		this.jdbc = jdbc;
		this.json = json;
		this.dataSource = dataSource;
		this.streams = streams;
	}

	// --- Publishing (synchronous, inside the caller's transaction) --------------------------------

	@EventListener
	void onDocumentChanged(DocumentChangedEvent event) {
		notify(new Message(event.kind().eventName(), event.workspaceId(), event.documentId(), null, event.document()));
	}

	@EventListener
	void onMemberRemoved(WorkspaceEvents.MemberRemoved event) {
		notify(new Message(MEMBER_REMOVED, event.workspaceId(), null, event.userId(), null));
	}

	@EventListener
	void onWorkspaceDeleted(WorkspaceEvents.WorkspaceDeleted event) {
		notify(new Message(WORKSPACE_DELETED, event.workspaceId(), null, null, null));
	}

	private void notify(Message message) {
		String payload = this.json.writeValueAsString(message);
		if (payload.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > MAX_PAYLOAD_BYTES) {
			payload = this.json.writeValueAsString(new Message(message.kind(), message.workspaceId(),
					message.documentId(), message.userId(), null));
		}
		this.jdbc.sql("SELECT pg_notify(:channel, :payload)")
			.param("channel", CHANNEL)
			.param("payload", payload)
			.query()
			.rowSet();
	}

	// --- Receiving (one listener thread per replica) -----------------------------------------------

	void receive(String payload) {
		Message message;
		try {
			message = this.json.readValue(payload, Message.class);
		}
		catch (JacksonException ex) {
			log.warn("Ignoring malformed live-update notification: {}", ex.getMessage());
			return;
		}
		switch (message.kind()) {
			case MEMBER_REMOVED -> this.streams.closeFor(message.workspaceId(), message.userId());
			case WORKSPACE_DELETED -> this.streams.closeAll(message.workspaceId());
			default -> this.streams.deliver(message.kind(), message.workspaceId(), message.documentId(),
					message.document());
		}
	}

	@Override
	public void start() {
		this.listener = new PostgresNotificationListener(this.dataSource, CHANNEL, this::receive).start();
		try {
			// Normally immediate; bounded so a database outage at startup does not block the application.
			if (!this.listener.awaitListening(java.time.Duration.ofSeconds(10))) {
				log.warn("Live updates are not listening yet (database unavailable?); retrying in the background");
			}
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
		}
	}

	/** Before the web server accepts requests, so no stream misses an early change. */
	@Override
	public int getPhase() {
		return 0;
	}

	@Override
	public void stop() {
		if (this.listener != null) {
			this.listener.close();
			this.listener = null;
		}
	}

	@Override
	public boolean isRunning() {
		return this.listener != null;
	}

	/** For tests: a second listener, as another replica would run it. */
	PostgresNotificationListener newListener(java.util.function.Consumer<String> handler) {
		return new PostgresNotificationListener(this.dataSource, CHANNEL, handler).start();
	}

	/** For tests: whether this replica's listener is ready. */
	boolean awaitListening(java.time.Duration timeout) throws InterruptedException {
		return this.listener != null && this.listener.awaitListening(timeout);
	}

}
