package dev.gitlink.core.publish;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import dev.gitlink.core.git.GitTransport;
import dev.gitlink.core.manifest.ManifestCodec;
import dev.gitlink.core.manifest.SyncManifest;
import dev.gitlink.core.publish.ManifestBuilder.PublishSettings;
import dev.gitlink.core.publish.Publisher.HistoryMode;

class PublisherTest {

	@TempDir
	Path root;

	Path game;
	Path repo;
	String url;

	@BeforeEach
	void setup() throws Exception {
		final Path bare = root.resolve("remote.git");
		try (Git ignored = Git.init().setBare(true).setDirectory(bare.toFile()).setInitialBranch("dist").call()) {
			assertNotNull(ignored.getRepository());
		}
		game = Files.createDirectories(root.resolve("game"));
		repo = root.resolve("repo");
		url = bare.toUri().toString();
	}

	private void modJar(String name, String id) throws Exception {
		final Path file = game.resolve("mods").resolve(name);
		Files.createDirectories(file.getParent());
		try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(file))) {
			zip.putNextEntry(new ZipEntry("fabric.mod.json"));
			zip.write(("{\"schemaVersion\":1,\"id\":\"" + id + "\",\"name\":\"" + id + "\",\"version\":\"1.0\",\"environment\":\"*\"}")
					.getBytes(StandardCharsets.UTF_8));
			zip.closeEntry();
		}
	}

	private void text(String rel, String content) throws Exception {
		final Path file = game.resolve(rel);
		Files.createDirectories(file.getParent());
		Files.writeString(file, content, StandardCharsets.UTF_8);
	}

	@Test
	void publishesOnlyShippedFilesAndClassifiesMods() throws Exception {
		modJar("jei.jar", "jei");
		modJar("lithium.jar", "lithium");
		modJar("foo.jar", "custom-perf");
		text("config/common.toml", "a=1");
		text("config/gitlink.json", "{}");       // never leaves the server
		text("config/secret.local.toml", "s=1"); // ignored by default pattern
		text("resourcepacks/pack.zip", "zip");
		text("world/level.dat", "nope");         // not a managed folder

		final PublishSettings settings = new PublishSettings(true,
				List.of("config/*.secret.toml", "**/*.local.*"), true, true, List.of(), Set.of(), Set.of("custom-perf"));
		final Publisher publisher = new Publisher(game, repo, settings, HistoryMode.SNAPSHOT);

		final Publisher.PublishResult r = publisher.publish("0.1.0", "26.4", "0.20.1", url, "dist", null);

		assertTrue(r.changed());
		assertNotNull(r.commitId());
		assertTrue(Files.exists(repo.resolve("mods/jei.jar")));
		assertTrue(Files.exists(repo.resolve("config/common.toml")));
		assertTrue(Files.exists(repo.resolve("resourcepacks/pack.zip")));
		assertFalse(Files.exists(repo.resolve("mods/lithium.jar")), "server-only mods stay on the server");
		assertFalse(Files.exists(repo.resolve("mods/foo.jar")));
		assertFalse(Files.exists(repo.resolve("config/gitlink.json")));
		assertFalse(Files.exists(repo.resolve("config/secret.local.toml")));

		final SyncManifest m = ManifestCodec.read(repo.resolve(SyncManifest.FILE_NAME));
		assertEquals(3, m.mods().size(), "server-only mods are listed for diagnostics");
		assertEquals(3, m.shippedEntries().count());
		assertEquals(r.contentHash(), m.contentHash());

		// a client cloning the remote sees exactly the same manifest
		try (GitTransport git = GitTransport.cloneShallow(root.resolve("clone"), url, "dist", null)) {
			final SyncManifest remote = ManifestCodec.read(root.resolve("clone").resolve(SyncManifest.FILE_NAME));
			assertEquals(m.contentHash(), remote.contentHash());
		}

		// second publish without changes: no new commit, same hash
		final Publisher.PublishResult again = publisher.publish("0.1.0", "26.4", "0.20.1", url, "dist", null);
		assertFalse(again.changed());
		assertEquals(r.contentHash(), again.contentHash());
	}

	@Test
	void removedFilesDisappearFromTheRepository() throws Exception {
		modJar("jei.jar", "jei");
		modJar("extra.jar", "extra");
		final PublishSettings settings = PublishSettings.defaults();
		final Publisher publisher = new Publisher(game, repo, settings, HistoryMode.SNAPSHOT);
		publisher.publish("0.1.0", "26.4", "0.20.1", url, "dist", null);
		assertTrue(Files.exists(repo.resolve("mods/extra.jar")));

		Files.delete(game.resolve("mods/extra.jar"));
		publisher.publish("0.1.0", "26.4", "0.20.1", url, "dist", null);
		assertFalse(Files.exists(repo.resolve("mods/extra.jar")));
		assertTrue(Files.exists(repo.resolve("mods/jei.jar")));
		assertEquals(1, ManifestCodec.read(repo.resolve(SyncManifest.FILE_NAME)).mods().size());
	}

	@Test
	void globMatching() {
		assertTrue(ManifestBuilder.matchesAny("config/secret.local.toml", List.of("**/*.local.*")));
		assertTrue(ManifestBuilder.matchesAny("config/gitlink.json", List.of("gitlink.json")));
		assertTrue(ManifestBuilder.matchesAny("config/a/b/c.toml", List.of("config/a/**")));
		assertFalse(ManifestBuilder.matchesAny("config/keep.toml", List.of("*.json")));
	}
}
