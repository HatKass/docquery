package dev.docquery.api.demo;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.stream.Stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import dev.docquery.api.document.DocumentService;
import dev.docquery.api.document.DocumentType;
import dev.docquery.api.user.CurrentUser;
import dev.docquery.api.workspace.WorkspaceEvents;

/**
 * Puts the public demo back into its initial state (see docs/deployment.md, "Resetting the demo"):
 * <ol>
 * <li>deletes every workspace the shared demo accounts created, except the demo workspace;</li>
 * <li>empties the demo workspace (documents, chunks, stored files, conversations), restores its name and
 * its members to the seed (owner / member / viewer), removing anyone else;</li>
 * <li>clears today's question and upload counters of the demo accounts;</li>
 * <li>uploads the sample documents again, as the demo owner (the worker indexes them).</li>
 * </ol>
 * Usage ledgers are never touched: the daily spending cap keeps counting what was spent today. Other
 * users (e.g. the platform admin) and their workspaces are left alone. The ids match the demo seed
 * ({@code db/demo/R__demo_workspace.sql}) and the realm exports.
 */
@Service
public class DemoReset {

	private static final Logger log = LoggerFactory.getLogger(DemoReset.class);

	public static final UUID DEMO_WORKSPACE_ID = UUID.fromString("00000000-0000-4000-8000-000000000001");

	static final String DEMO_WORKSPACE_NAME = "Demo workspace";

	static final UUID OWNER_ID = UUID.fromString("00000000-0000-4000-8000-000000000101");

	static final UUID MEMBER_ID = UUID.fromString("00000000-0000-4000-8000-000000000102");

	static final UUID VIEWER_ID = UUID.fromString("00000000-0000-4000-8000-000000000103");

	static final List<UUID> DEMO_USERS = List.of(OWNER_ID, MEMBER_ID, VIEWER_ID);

	/** What one reset did. */
	public record Result(int workspacesDeleted, int documentsDeleted, int conversationsDeleted, int membersRemoved,
			int samplesUploaded) {
	}

	private final JdbcClient jdbc;

	private final TransactionTemplate transactions;

	private final ApplicationEventPublisher events;

	private final DocumentService documents;

	DemoReset(JdbcClient jdbc, TransactionTemplate transactions, ApplicationEventPublisher events,
			DocumentService documents) {
		this.jdbc = jdbc;
		this.transactions = transactions;
		this.events = events;
		this.documents = documents;
	}

	/** @param sampleDirectory files to upload into the demo workspace (README files are skipped) */
	public Result reset(Path sampleDirectory) {
		List<Path> samples = samples(sampleDirectory);
		CurrentUser owner = demoOwner();
		int[] counts = this.transactions.execute(status -> {
			List<UUID> workspaces = this.jdbc.sql("""
					SELECT id FROM workspace WHERE created_by IN (:users) AND id <> :demo FOR UPDATE
					""").param("users", DEMO_USERS).param("demo", DEMO_WORKSPACE_ID).query(UUID.class).list();
			for (UUID id : workspaces) {
				// Rows go by cascade; stored files and live streams follow the event (after commit).
				this.jdbc.sql("DELETE FROM workspace WHERE id = :id").param("id", id).update();
				this.events.publishEvent(new WorkspaceEvents.WorkspaceDeleted(id));
			}
			this.jdbc.sql("""
					INSERT INTO workspace (id, name, created_by) VALUES (:demo, :name, :owner)
					ON CONFLICT (id) DO UPDATE SET name = EXCLUDED.name
					""").param("demo", DEMO_WORKSPACE_ID).param("name", DEMO_WORKSPACE_NAME).param("owner", OWNER_ID).update();
			int conversations = this.jdbc.sql("DELETE FROM conversation WHERE workspace_id = :demo")
				.param("demo", DEMO_WORKSPACE_ID)
				.update();
			List<UUID> removed = this.jdbc.sql("""
					DELETE FROM workspace_member WHERE workspace_id = :demo AND user_id NOT IN (:users) RETURNING user_id
					""").param("demo", DEMO_WORKSPACE_ID).param("users", DEMO_USERS).query(UUID.class).list();
			removed.forEach(userId -> this.events.publishEvent(new WorkspaceEvents.MemberRemoved(DEMO_WORKSPACE_ID, userId)));
			this.jdbc.sql("""
					INSERT INTO workspace_member (workspace_id, user_id, role)
					VALUES (:demo, :owner, 'OWNER'), (:demo, :member, 'MEMBER'), (:demo, :viewer, 'VIEWER')
					ON CONFLICT (workspace_id, user_id) DO UPDATE SET role = EXCLUDED.role
					""")
				.param("demo", DEMO_WORKSPACE_ID)
				.param("owner", OWNER_ID)
				.param("member", MEMBER_ID)
				.param("viewer", VIEWER_ID)
				.update();
			this.jdbc.sql("DELETE FROM daily_usage_counter WHERE user_id IN (:users) AND usage_date = :today")
				.param("users", DEMO_USERS)
				.param("today", LocalDate.now(ZoneOffset.UTC))
				.update();
			return new int[] { workspaces.size(), conversations, removed.size() };
		});
		int documentsDeleted = this.documents.deleteAllForMaintenance(DEMO_WORKSPACE_ID);
		int uploaded = 0;
		for (Path sample : samples) {
			this.documents.upload(DEMO_WORKSPACE_ID, new PathMultipartFile(sample, mediaType(sample)), owner);
			uploaded++;
		}
		Result result = new Result(counts[0], documentsDeleted, counts[1], counts[2], uploaded);
		log.info("Demo reset: {}", result);
		return result;
	}

	private CurrentUser demoOwner() {
		return this.jdbc.sql("SELECT id, subject, username, email, display_name FROM app_user WHERE id = :id")
			.param("id", OWNER_ID)
			.query((rs, i) -> new CurrentUser(rs.getObject("id", UUID.class), rs.getString("subject"),
					rs.getString("username"), rs.getString("email"), rs.getString("display_name")))
			.optional()
			.orElseThrow(() -> new IllegalStateException(
					"The demo users are missing: the demo reset needs DEMO_SEED_ENABLED=true (demo seed)."));
	}

	static List<Path> samples(Path directory) {
		if (!Files.isDirectory(directory)) {
			throw new IllegalArgumentException("Sample directory not found: " + directory.toAbsolutePath()
					+ " (set DEMO_SAMPLE_DIR / docquery.demo.reset.sample-dir)");
		}
		try (Stream<Path> files = Files.list(directory)) {
			return files.filter(Files::isRegularFile)
				.filter(f -> !f.getFileName().toString().toLowerCase(Locale.ROOT).startsWith("readme"))
				.filter(f -> mediaType(f) != null)
				.sorted()
				.toList();
		}
		catch (IOException ex) {
			throw new UncheckedIOException(ex);
		}
	}

	/** The upload's declared type; the API detects the real one from the content anyway. */
	static String mediaType(Path file) {
		String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
		for (DocumentType type : DocumentType.values()) {
			if (type.extensions().stream().anyMatch(ext -> name.endsWith("." + ext))) {
				return type.mediaType();
			}
		}
		return null;
	}

}
