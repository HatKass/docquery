package dev.docquery.api.demo;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

import dev.docquery.api.support.ApiIntegrationTest;
import dev.docquery.api.support.SampleFiles;
import dev.docquery.api.support.TestUser;

/** The documented demo reset (docs/deployment.md, "Resetting the demo"). */
class DemoResetTests extends ApiIntegrationTest {

	/** The seeded demo accounts (fixed Keycloak user ids in both realm exports). */
	static final TestUser OWNER = new TestUser("6f1c1a3e-0c55-4c1b-9d7e-1a2b3c4d0001", "owner");

	static final TestUser MEMBER = new TestUser("6f1c1a3e-0c55-4c1b-9d7e-1a2b3c4d0002", "member");

	static final String DEMO = "/api/workspaces/" + DemoReset.DEMO_WORKSPACE_ID;

	@Autowired
	DemoReset reset;

	@Autowired
	JdbcClient jdbc;

	@TempDir
	Path samples;

	@Test
	void resetRestoresTheDemoWorkspaceAndRemovesWhatVisitorsCreated() throws IOException {
		this.api.signIn(OWNER);
		this.api.signIn(MEMBER);
		TestUser visitor = TestUser.random("visitor");
		TestUser admin = TestUser.randomAdmin("platform-admin");
		this.api.signIn(visitor);
		this.api.signIn(admin);
		// What visitors of a public demo do with the shared accounts:
		UUID visitorsWorkspace = this.api.createWorkspace(MEMBER, "Visitor's workspace");
		this.api.patch(OWNER, DEMO, "{\"name\":\"Renamed by a visitor\"}");
		this.api.addMember(OWNER, DemoReset.DEMO_WORKSPACE_ID, visitor, "MEMBER");
		this.api.uploadDocument(MEMBER, DemoReset.DEMO_WORKSPACE_ID, "uploaded-by-visitor.txt",
				SampleFiles.text("visitor content"));
		UUID conversation = this.api.createConversation(MEMBER, DemoReset.DEMO_WORKSPACE_ID);
		this.api.askAndRead(MEMBER, DemoReset.DEMO_WORKSPACE_ID, conversation, "Anything?");
		// Someone else's workspace must survive.
		UUID adminsWorkspace = this.api.createWorkspace(admin, "Admin's own");
		long ledgerBefore = this.jdbc.sql("SELECT count(*) FROM chat_usage").query(Long.class).single();

		Files.writeString(this.samples.resolve("policy.md"), "# Policy\n\nData is kept for 90 days. " + UUID.randomUUID());
		Files.writeString(this.samples.resolve("notes.txt"), "Plain notes " + UUID.randomUUID());
		Files.writeString(this.samples.resolve("README.md"), "Not a sample");
		DemoReset.Result result = this.reset.reset(this.samples);

		assertThat(result.workspacesDeleted()).isGreaterThanOrEqualTo(1);
		assertThat(result.documentsDeleted()).isGreaterThanOrEqualTo(1);
		assertThat(result.conversationsDeleted()).isGreaterThanOrEqualTo(1);
		assertThat(result.membersRemoved()).isEqualTo(1);
		assertThat(result.samplesUploaded()).isEqualTo(2);

		assertThat(this.api.get(MEMBER, "/api/workspaces/" + visitorsWorkspace)).hasStatus4xxClientError();
		assertThat(this.api.get(admin, "/api/workspaces/" + adminsWorkspace)).hasStatusOk();
		assertThat(this.api.get(visitor, DEMO)).hasStatus4xxClientError();
		assertThat(this.api.get(OWNER, DEMO)).bodyJson().extractingPath("$.name").isEqualTo("Demo workspace");
		assertThat(this.api.get(OWNER, DEMO + "/members")).bodyJson().extractingPath("$.length()").isEqualTo(3);
		List<String> names = this.jdbc.sql("SELECT filename FROM document WHERE workspace_id = :ws ORDER BY filename")
			.param("ws", DemoReset.DEMO_WORKSPACE_ID)
			.query(String.class)
			.list();
		assertThat(names).containsExactly("notes.txt", "policy.md");
		assertThat(this.api.get(MEMBER, DEMO + "/conversations")).bodyJson().extractingPath("$.length()").isEqualTo(0);
		assertThat(this.api.get(MEMBER, "/api/me/quotas")).bodyJson()
			.extractingPath("$.questionsToday.used")
			.isEqualTo(0);
		// Spending is history: the daily spending cap keeps counting it.
		assertThat(this.jdbc.sql("SELECT count(*) FROM chat_usage").query(Long.class).single()).isEqualTo(ledgerBefore);
	}

}
