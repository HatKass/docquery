package dev.docquery.api.document;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import javax.sql.DataSource;

import org.postgresql.PGConnection;
import org.postgresql.PGNotification;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Receives PostgreSQL {@code NOTIFY}s on one channel, on a dedicated thread with its own connection
 * (held for the listener's lifetime). Reconnects with backoff after a database outage; notifications
 * sent while disconnected are lost, which live updates tolerate (browsers reload the list whenever their
 * stream reconnects).
 */
final class PostgresNotificationListener implements AutoCloseable {

	private static final Logger log = LoggerFactory.getLogger(PostgresNotificationListener.class);

	private static final Duration POLL = Duration.ofMillis(500);

	private static final Duration MAX_BACKOFF = Duration.ofSeconds(30);

	private final DataSource dataSource;

	private final String channel;

	private final Consumer<String> handler;

	private final Thread thread;

	private final CountDownLatch listening = new CountDownLatch(1);

	private volatile boolean running = true;


	/** @param channel a constant SQL identifier (never user input) */
	PostgresNotificationListener(DataSource dataSource, String channel, Consumer<String> handler) {
		if (!channel.matches("[a-z_][a-z0-9_]*")) {
			throw new IllegalArgumentException("Invalid channel name: " + channel);
		}
		this.dataSource = dataSource;
		this.channel = channel;
		this.handler = handler;
		this.thread = Thread.ofPlatform().name("pg-listen-" + channel).daemon().unstarted(this::run);
	}

	PostgresNotificationListener start() {
		this.thread.start();
		return this;
	}

	/** For tests: waits until LISTEN is in effect, so notifications sent afterwards are received. */
	boolean awaitListening(Duration timeout) throws InterruptedException {
		return this.listening.await(timeout.toMillis(), TimeUnit.MILLISECONDS);
	}

	private void run() {
		Duration backoff = Duration.ofSeconds(1);
		while (this.running) {
			try (Connection conn = this.dataSource.getConnection()) {
				conn.setAutoCommit(true);
				try (Statement statement = conn.createStatement()) {
					statement.execute("LISTEN " + this.channel);
				}
				PGConnection pg = conn.unwrap(PGConnection.class);
				log.debug("Listening on PostgreSQL channel {}", this.channel);
				this.listening.countDown();
				backoff = Duration.ofSeconds(1);
				while (this.running) {
					PGNotification[] notifications = pg.getNotifications((int) POLL.toMillis());
					if (notifications == null) {
						continue;
					}
					for (PGNotification notification : notifications) {
						dispatch(notification.getParameter());
					}
				}
			}
			catch (SQLException | RuntimeException ex) {
				if (!this.running) {
					return;
				}
				log.warn("Live-update channel {} lost its database connection ({}); reconnecting in {} s",
						this.channel, ex.getMessage(), backoff.toSeconds());
				sleep(backoff);
				backoff = backoff.multipliedBy(2).compareTo(MAX_BACKOFF) > 0 ? MAX_BACKOFF : backoff.multipliedBy(2);
			}
		}
	}

	private void dispatch(String payload) {
		try {
			this.handler.accept(payload);
		}
		catch (RuntimeException ex) {
			// One bad notification must not stop the listener.
			log.warn("Could not handle a notification on channel {}: {}", this.channel, ex.toString());
		}
	}

	private void sleep(Duration duration) {
		try {
			Thread.sleep(duration);
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			this.running = false;
		}
	}

	@Override
	public void close() {
		// The thread notices within one poll interval and returns its connection to the pool normally
		// (aborting the connection instead makes the pool log it as broken on every shutdown).
		this.running = false;
		try {
			this.thread.join(Duration.ofSeconds(5));
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
		}
	}

}
