package dev.gitlink.core.git;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;

import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Exercises the server → bare remote → shallow client path purely with JGit (file transport). */
class GitTransportTest {

	@TempDir
	Path root;

	Path server;
	Path client;
	String url;

	@BeforeEach
	void setup() throws Exception {
		final Path bare = root.resolve("remote.git");
		try (Git git = Git.init().setBare(true).setDirectory(bare.toFile()).setInitialBranch("dist").call()) {
			assertNotNull(git.getRepository());
		}
		server = root.resolve("server");
		client = root.resolve("client");
		url = bare.toUri().toString();
	}

	@Test
	void tokenIsSentAsThePassword() throws Exception {
		// GitHub rejects a PAT in the username slot and an empty password is never sent at all
		assertNull(GitTransport.credentials(null));
		assertNull(GitTransport.credentials("  "));
		final var provider = GitTransport.credentials("ghp_example");
		assertNotNull(provider);
		final var user = new org.eclipse.jgit.transport.CredentialItem.Username();
		final var password = new org.eclipse.jgit.transport.CredentialItem.Password();
		assertTrue(provider.get(new org.eclipse.jgit.transport.URIish("https://github.com/a/b.git"), user, password));
		assertEquals("x-access-token", user.getValue());
		assertEquals("ghp_example", String.valueOf(password.getValue()));
	}

	@Test
	void snapshotPublishAndShallowClient() throws Exception {
		// --- server: first publish creates the branch, second publish rewrites the single commit
		try (GitTransport git = GitTransport.open(server, url, "dist", null)) {
			assertFalse(git.hasHead());
			Files.writeString(server.resolve("a.txt"), "one");
			git.stageAll();
			final String first = git.commit("snap 1", true);
			assertNotNull(first);
			assertEquals("OK", git.push(true));
			assertTrue(git.isClean());
		}
		try (GitTransport git = GitTransport.open(server, url, "dist", null)) {
			assertNull(git.commit("nothing", true), "empty commit is reported as null");
			Files.writeString(server.resolve("a.txt"), "two");
			Files.writeString(server.resolve("b.txt"), "bee");
			git.stageAll();
			final String second = git.commit("snap 2", true);
			assertNotNull(second);
			git.push(true);
		}
		try (GitTransport git = GitTransport.open(server, url, "dist", null)) {
			final var log = git.log(10).iterator();
			assertTrue(log.hasNext());
			assertEquals("snap 2", log.next().getShortMessage());
			assertFalse(log.hasNext(), "snapshot branch keeps exactly one commit");
		}

		// --- client: shallow clone sees the latest snapshot
		try (GitTransport git = GitTransport.cloneShallow(client, url, "dist", null)) {
			assertEquals("two", Files.readString(client.resolve("a.txt")));
			assertTrue(Files.exists(client.resolve(".git/shallow")), "clone is shallow");
		}

		// --- server: third publish removes a file
		try (GitTransport git = GitTransport.open(server, url, "dist", null)) {
			Files.delete(server.resolve("b.txt"));
			git.stageAll();
			assertNotNull(git.commit("snap 3", true));
			git.push(true);
		}

		// --- client: fetch + hard reset mirrors the branch, including deletions and local junk
		Files.writeString(client.resolve("junk.txt"), "scratch");
		try (GitTransport git = GitTransport.open(client, url, "dist", null)) {
			git.fetchAndReset(true);
			assertFalse(Files.exists(client.resolve("b.txt")));
			assertFalse(Files.exists(client.resolve("junk.txt")), "clean -fd removes untracked files");
			assertTrue(git.isClean());
			assertNotNull(git.headId());
		}
	}

	@Test
	void sanitizesTokensInUrls() {
		assertEquals("https://***@github.com/x.git", GitTransportException.sanitize("https://ghp_secret@github.com/x.git"));
		assertEquals("", GitTransportException.sanitize(null));
	}
}
