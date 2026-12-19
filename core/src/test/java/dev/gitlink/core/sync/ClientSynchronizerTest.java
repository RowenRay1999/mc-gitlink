package dev.gitlink.core.sync;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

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
import dev.gitlink.core.util.SafePaths;

/**
 * End-to-end on the client side against a real (local, bare) git remote:
 * server working copy → push → ClientSynchronizer → game directory.
 */
class ClientSynchronizerTest {

	@TempDir
	Path root;

	Path gameDir;
	Path server;
	String url;

	@BeforeEach
	void setup() throws Exception {
		final Path remote = root.resolve("remote.git");
		try (Git git = Git.init().setBare(true).setDirectory(remote.toFile()).setInitialBranch("dist").call()) {
			assertTrue(git.getRepository() != null);
		}
		gameDir = Files.createDirectories(root.resolve("game"));
		server = Files.createDirectories(root.resolve("server"));
		url = remote.toUri().toString();
	}

	// --- helpers ---------------------------------------------------------------------

	private void write(String rel, String content) throws IOException {
		final Path file = server.resolve(rel);
		Files.createDirectories(file.getParent());
		Files.writeString(file, content, StandardCharsets.UTF_8);
	}

	private void writeJar(String rel, String modId) throws IOException {
		final Path file = server.resolve(rel);
		Files.createDirectories(file.getParent());
		try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(file))) {
			zip.putNextEntry(new ZipEntry("fabric.mod.json"));
			zip.write(("{\"schemaVersion\":1,\"id\":\"" + modId + "\",\"version\":\"1.0\",\"environment\":\"*\"}").getBytes(StandardCharsets.UTF_8));
			zip.closeEntry();
		}
	}

	private ManifestEntry entry(String rel) throws IOException {
		final Path p = server.resolve(rel);
		return new ManifestEntry(null, null, null, rel, Hashing.sha256(p), Files.size(p), "*", EntrySide.BOTH);
	}

	private ManifestEntry modEntry(String rel, String id) throws IOException {
		final Path p = server.resolve(rel);
		return new ManifestEntry(id, id, "1.0", rel, Hashing.sha256(p), Files.size(p), "*", EntrySide.BOTH);
	}

	/** Writes a manifest from the given entries, commits everything as a snapshot and force-pushes. */
	private String publish(List<ManifestEntry> entries) throws Exception {
		final SyncManifest m = new SyncManifest(SyncManifest.SCHEMA_VERSION, "0.1.0", "26.4", "0.20.1", "now", "",
				entries.stream().filter(e -> e.file().startsWith("mods/")).toList(),
				entries.stream().filter(e -> e.file().startsWith("resourcepacks/")).toList(),
				entries.stream().filter(e -> e.file().startsWith("shaderpacks/")).toList(),
				entries.stream().filter(e -> e.file().startsWith("config/")).toList()).withContentHash();
		ManifestCodec.write(m, server.resolve(SyncManifest.FILE_NAME));
		try (GitTransport git = GitTransport.open(server, url, "dist", null)) {
			git.stageAll();
			assertNotNullOrPush(git);
		}
		return m.contentHash();
	}

	/** Commits the server working copy as-is (manifest untouched). */
	private void commitAndPush() throws Exception {
		try (GitTransport git = GitTransport.open(server, url, "dist", null)) {
			git.stageAll();
			assertNotNullOrPush(git);
		}
	}

	private static void assertNotNullOrPush(GitTransport git) throws Exception {
		if (git.commit("snapshot", true) != null) {
			git.push(true);
		}
	}

	private ClientSynchronizer.SyncResult sync(String hash) throws Exception {
		return new ClientSynchronizer(gameDir, root.resolve("repos"), 5).sync(
				new ClientSynchronizer.SyncTarget(url, "dist", hash, null, true), ClientSynchronizer.ProgressListener.NOOP);
	}

	// --- tests -----------------------------------------------------------------------

	@Test
	void freshClientGetsEverythingAndRecordsState() throws Exception {
		write("mods/shared.jar", "shared");
		write("config/common.toml", "a=1");
		final String hash = publish(List.of(entry("mods/shared.jar"), entry("config/common.toml")));

		final ClientSynchronizer.SyncResult result = sync(hash);

		assertFalse(result.alreadyCurrent());
		assertEquals(2, result.apply().applied());
		assertEquals("shared", Files.readString(gameDir.resolve("mods/shared.jar")));
		final LocalState state = LocalState.load(gameDir);
		assertEquals(hash, state.contentHash());
		assertEquals(2, state.files().size());
		assertFalse(Files.exists(gameDir.resolve(".git")), "the clone lives outside the game dir's managed folders");
	}

	@Test
	void hashMismatchWithServerIsRejectedBeforeTouchingFiles() throws Exception {
		write("mods/a.jar", "a");
		publish(List.of(entry("mods/a.jar")));

		assertThrows(SyncException.class, () -> sync("deadbeef"));
		assertFalse(Files.exists(gameDir.resolve("mods/a.jar")));
	}

	@Test
	void fileNotMatchingManifestIsRejected() throws Exception {
		write("mods/a.jar", "a");
		final String hash = publish(List.of(entry("mods/a.jar")));
		write("mods/a.jar", "tampered after the manifest was built");
		commitAndPush(); // the file changes but the manifest on disk is not regenerated

		final SyncException ex = assertThrows(SyncException.class, () -> sync(hash));
		assertTrue(ex.getMessage().contains("mismatch"), ex.getMessage());
		assertFalse(Files.exists(gameDir.resolve("mods/a.jar")), "nothing is copied before verification passes");
	}

	@Test
	void updateRemoveAndUnmanagedBackup() throws Exception {
		write("mods/a.jar", "v1");
		write("mods/old.jar", "old");
		final String v1 = publish(List.of(entry("mods/a.jar"), entry("mods/old.jar")));
		sync(v1);
		Files.createDirectories(gameDir.resolve("config"));
		Files.writeString(gameDir.resolve("config/user.toml"), "mine");

		Files.delete(server.resolve("mods/old.jar"));
		write("mods/a.jar", "v2");
		write("config/common.toml", "c");
		final String v2 = publish(List.of(entry("mods/a.jar"), entry("config/common.toml")));

		final SyncPlan plan = new SyncPlanner(gameDir, LocalState.load(gameDir)).plan(ManifestCodec.read(server.resolve(SyncManifest.FILE_NAME)));
		assertEquals(ActionType.UPDATE, plan.actions().stream().filter(a -> a.file().equals("mods/a.jar")).findFirst().orElseThrow().type());
		assertEquals(ActionType.REMOVE, plan.actions().stream().filter(a -> a.file().equals("mods/old.jar")).findFirst().orElseThrow().type());
		assertTrue(plan.requiresRestart());

		final ClientSynchronizer.SyncResult r = sync(v2);

		assertEquals("v2", Files.readString(gameDir.resolve("mods/a.jar")));
		assertFalse(Files.exists(gameDir.resolve("mods/old.jar")));
		assertEquals("mine", Files.readString(gameDir.resolve("config/user.toml")), "unmanaged user files are never touched");
		assertTrue(r.apply().backupDir() != null && Files.exists(r.apply().backupDir().resolve("a.jar")), "old version was backed up");
		assertEquals(2, LocalState.load(gameDir).files().size());
	}

	@Test
	void secondSyncIsANoOp() throws Exception {
		write("mods/a.jar", "a");
		final String hash = publish(List.of(entry("mods/a.jar")));
		sync(hash);
		final ClientSynchronizer.SyncResult again = sync(hash);
		assertTrue(again.alreadyCurrent());
		assertEquals(0, again.apply().applied());
	}

	@Test
	void duplicateModJarIsRemovedAndBackedUp() throws Exception {
		writeJar("mods/jei-1.0.jar", "jei");
		final String hash = publish(List.of(modEntry("mods/jei-1.0.jar", "jei")));
		final Path mods = Files.createDirectories(gameDir.resolve("mods"));
		try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(mods.resolve("jei-0.9-copy.jar")))) {
			zip.putNextEntry(new ZipEntry("fabric.mod.json"));
			zip.write("{\"id\":\"jei\",\"version\":\"0.9\"}".getBytes(StandardCharsets.UTF_8));
			zip.closeEntry();
		}
		try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(mods.resolve("unrelated.jar")))) {
			zip.putNextEntry(new ZipEntry("fabric.mod.json"));
			zip.write("{\"id\":\"other\",\"version\":\"1\"}".getBytes(StandardCharsets.UTF_8));
			zip.closeEntry();
		}

		final ClientSynchronizer.SyncResult r = sync(hash);

		final String diag = "plan=" + r.plan().actions() + " apply=" + r.apply() + " files=" + List.of(mods.toFile().list());
		assertEquals(1, r.plan().count(ActionType.REMOVE), diag);
		assertFalse(Files.exists(mods.resolve("jei-0.9-copy.jar")), diag);
		assertTrue(Files.exists(mods.resolve("unrelated.jar")), diag);
		assertTrue(r.apply().backupDir() != null && Files.exists(r.apply().backupDir().resolve("jei-0.9-copy.jar")), diag);
	}

	@Test
	void stateSurvivesRoundTrip(@TempDir Path dir) throws Exception {
		final LocalState s = new LocalState("abc", Map.of("mods/a.jar", "1", "config/x.toml", "2"));
		s.save(dir);
		assertEquals(s, LocalState.load(dir));
		assertEquals(LocalState.empty(), LocalState.load(dir.resolve("nope")));
	}

	@Test
	void pathOutsideManagedRootsIsRefused(@TempDir Path dir) {
		assertThrows(IllegalArgumentException.class, () -> SafePaths.resolveUnder(dir, "../escape"));
		assertThrows(IllegalArgumentException.class, () -> SafePaths.resolveUnder(dir, "world/level.dat"));
	}
}
