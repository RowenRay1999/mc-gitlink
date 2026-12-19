package dev.gitlink.gui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import dev.gitlink.core.git.GitTransport;
import dev.gitlink.core.hashing.Hashing;
import dev.gitlink.core.manifest.EntrySide;
import dev.gitlink.core.manifest.ManifestCodec;
import dev.gitlink.core.manifest.ManifestEntry;
import dev.gitlink.core.manifest.SyncManifest;
import dev.gitlink.core.sync.ClientSynchronizer;
import dev.gitlink.core.sync.ClientSynchronizer.Prepared;
import dev.gitlink.core.sync.SyncException;

/** The GUI's two-step flow (prepare → confirm → apply) against a real local bare remote. */
class SyncServiceTest {

	@TempDir
	Path root;

	Path instance;
	Path server;
	Path cache;
	String url;

	@BeforeEach
	void setup() throws Exception {
		final Path remote = root.resolve("remote.git");
		try (Git git = Git.init().setBare(true).setDirectory(remote.toFile()).setInitialBranch("dist").call()) {
			assertTrue(git.getRepository() != null);
		}
		instance = Files.createDirectories(root.resolve("game"));
		Files.createDirectories(instance.resolve("mods"));
		server = Files.createDirectories(root.resolve("server"));
		cache = root.resolve("cache");
		url = remote.toUri().toString();
	}

	// --- helpers ---------------------------------------------------------------------

	private void write(String rel, String content) throws IOException {
		final Path file = server.resolve(rel);
		Files.createDirectories(file.getParent());
		Files.writeString(file, content, StandardCharsets.UTF_8);
	}

	private ManifestEntry entry(String rel) throws IOException {
		final Path p = server.resolve(rel);
		return new ManifestEntry(null, null, null, rel, Hashing.sha256(p), Files.size(p), "*", EntrySide.BOTH);
	}

	private String publish(List<ManifestEntry> entries) throws Exception {
		final SyncManifest m = new SyncManifest(SyncManifest.SCHEMA_VERSION, "0.2.0", "26.4", "0.20.1", "2026-12-19T10:00:00Z", "",
				entries.stream().filter(e -> e.file().startsWith("mods/")).toList(),
				entries.stream().filter(e -> e.file().startsWith("resourcepacks/")).toList(),
				entries.stream().filter(e -> e.file().startsWith("shaderpacks/")).toList(),
				entries.stream().filter(e -> e.file().startsWith("config/")).toList()).withContentHash();
		ManifestCodec.write(m, server.resolve(SyncManifest.FILE_NAME));
		try (GitTransport git = GitTransport.open(server, url, "dist", null)) {
			git.stageAll();
			if (git.commit("snapshot", true) != null) {
				git.push(true);
			}
		}
		return m.contentHash();
	}

	private SyncService service() {
		return new SyncService(instance, cache, 3);
	}

	private Prepared prepare(String expectedHash) throws Exception {
		return service().prepare(url, "dist", null, expectedHash, ClientSynchronizer.ProgressListener.NOOP);
	}

	// --- tests -----------------------------------------------------------------------

	@Test
	void prepareNeverTouchesTheInstance() throws Exception {
		write("mods/a.jar", "a");
		publish(List.of(entry("mods/a.jar")));

		final Prepared prepared = prepare(null);

		assertFalse(prepared.alreadyCurrent());
		assertEquals(1, prepared.plan().actions().size());
		assertEquals(1, prepared.plan().count(dev.gitlink.core.sync.ActionType.ADD));
		assertTrue(Files.isDirectory(cache), "the working copy is the cache");
		try (var listed = Files.list(instance.resolve("mods"))) {
			assertEquals(0, listed.count(), "nothing is imported before the user agrees");
		}
	}

	@Test
	void applyAfterConfirmImportsAndRecordsState() throws Exception {
		write("mods/a.jar", "a");
		write("config/common.toml", "x=1");
		final String hash = publish(List.of(entry("mods/a.jar"), entry("config/common.toml")));

		final Prepared prepared = prepare(null);
		final AtomicInteger asks = new AtomicInteger();
		final SyncService.Outcome outcome = service().apply(prepared, p -> {
			asks.incrementAndGet();
			return true;
		}, ClientSynchronizer.ProgressListener.NOOP);

		assertTrue(outcome.applied());
		assertEquals(1, asks.get());
		assertEquals("a", Files.readString(instance.resolve("mods/a.jar")));
		assertEquals("x=1", Files.readString(instance.resolve("config/common.toml")));
		assertEquals(hash, service().localState().contentHash());
		assertEquals(2, service().localState().files().size());
	}

	@Test
	void refusingThePlanLeavesTheInstanceUntouched() throws Exception {
		write("mods/a.jar", "a");
		publish(List.of(entry("mods/a.jar")));

		final SyncService.Outcome outcome = service().apply(prepare(null), p -> false, ClientSynchronizer.ProgressListener.NOOP);

		assertTrue(outcome.cancelled());
		assertFalse(outcome.applied());
		assertFalse(Files.exists(instance.resolve("mods/a.jar")));
		assertTrue(service().localState().isEmpty());
	}

	@Test
	void secondPullIsAlreadyCurrentAndSkipsTheConfirmation() throws Exception {
		write("mods/a.jar", "a");
		publish(List.of(entry("mods/a.jar")));
		service().apply(prepare(null), p -> true, ClientSynchronizer.ProgressListener.NOOP);

		final Prepared again = prepare(null);
		final AtomicInteger asks = new AtomicInteger();
		final SyncService.Outcome outcome = service().apply(again, p -> {
			asks.incrementAndGet();
			return false;
		}, ClientSynchronizer.ProgressListener.NOOP);

		assertTrue(outcome.alreadyCurrent());
		assertFalse(outcome.cancelled());
		assertEquals(0, asks.get(), "nothing to confirm when there is nothing to change");
	}

	@Test
	void pinnedHashMustMatch() throws Exception {
		write("mods/a.jar", "a");
		publish(List.of(entry("mods/a.jar")));

		assertThrows(SyncException.class, () -> prepare("deadbeef"));
	}

	@Test
	void inconsistentRepositoryIsRejectedWithoutPinnedHash() throws Exception {
		write("mods/a.jar", "a");
		publish(List.of(entry("mods/a.jar")));
		write("mods/a.jar", "tampered");
		try (GitTransport git = GitTransport.open(server, url, "dist", null)) {
			git.stageAll();
			git.commit("tamper", true);
			git.push(true);
		}

		assertThrows(SyncException.class, () -> prepare(null));
		assertFalse(Files.exists(instance.resolve("mods/a.jar")));
	}

	@Test
	void errorsAreExplainedToThePlayer() {
		assertTrue(SyncService.describe(new RuntimeException("cannot clone git@github.com:x/y.git: not authorized")).contains("SSH"));
		assertTrue(SyncService.describe(new RuntimeException("cannot clone https://x: https://github.com/a/b.git: not authorized")).contains("令牌"));
		assertTrue(SyncService.describe(new RuntimeException("cannot clone https://x: Invalid remote: origin")).contains("无法访问"));
		assertTrue(SyncService.describe(new RuntimeException("cannot fetch: Remote branch dist not found.")).contains("分支"));
		assertTrue(SyncService.describe(new IOException("manifest not found: /x/manifest.json")).contains("publish"));
		assertTrue(SyncService.describe(new RuntimeException("java.net.UnknownHostException: github.com")).contains("网络"));
		assertTrue(SyncService.describe(new SyncException("checksum mismatch for mods/a.jar")).contains("publish"));
	}

	@Test
	void clearCacheRemovesWorkingCopiesButNotTheInstance() throws Exception {
		write("mods/a.jar", "a");
		publish(List.of(entry("mods/a.jar")));
		service().apply(prepare(null), p -> true, ClientSynchronizer.ProgressListener.NOOP);

		SyncService.clearCache(cache);

		assertTrue(Files.isDirectory(cache) && Files.list(cache).count() == 0);
		assertEquals("a", Files.readString(instance.resolve("mods/a.jar")));
	}

	@Test
	void gameDirectoryHeuristic(@TempDir Path dir) throws Exception {
		assertFalse(SyncService.looksLikeGameDir(dir));
		Files.createDirectories(dir.resolve("mods"));
		assertTrue(SyncService.looksLikeGameDir(dir));
	}

	@Test
	void configRoundTripDropsTokenUnlessRemembered(@TempDir Path dir) throws Exception {
		final GuiConfig c = GuiConfig.defaults();
		c.repoUrl = "https://github.com/a/b.git";
		c.token = "ghp_secret";
		c.rememberToken = false;
		final GuiConfig saved = c.forSaving();
		assertEquals("", saved.token);
		assertEquals("ghp_secret", c.token, "forSaving does not mutate the live config");
		saved.rememberToken = true;
		saved.token = "ghp_secret";
		assertEquals("ghp_secret", saved.forSaving().token);
	}
}
