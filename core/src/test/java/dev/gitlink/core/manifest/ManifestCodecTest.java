package dev.gitlink.core.manifest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.google.gson.JsonParseException;

class ManifestCodecTest {

	private static ManifestEntry mod(String file, String sha, EntrySide side) {
		return new ManifestEntry(file.replaceAll("[^a-z]", ""), file, "1.0", file, sha, 10L, "*", side);
	}

	@Test
	void roundTripPreservesEverything(@TempDir Path dir) throws Exception {
		final SyncManifest manifest = new SyncManifest(SyncManifest.SCHEMA_VERSION, "0.1.0", "26.4", "0.20.1", "2026-12-19T00:00Z", "",
				List.of(mod("mods/shared.jar", "aaa", EntrySide.BOTH), mod("mods/lithium.jar", "bbb", EntrySide.SERVER_ONLY)),
				List.of(ManifestEntry.file("resourcepacks/pack.zip", "ccc", 100)),
				List.of(), List.of(ManifestEntry.file("config/shared.toml", "ddd", 20))).withContentHash();

		final Path file = dir.resolve("manifest.json");
		ManifestCodec.write(manifest, file);
		final SyncManifest back = ManifestCodec.read(file);

		assertEquals(manifest, back);
		assertEquals(2 + 1 + 1, back.allEntries().count());
		assertEquals(3, back.shippedEntries().count()); // server-only is not shipped
		assertEquals(64, back.contentHash().length());
	}

	@Test
	void contentHashIsOrderIndependentAndIgnoresServerOnly() {
		final ManifestEntry a = mod("mods/a.jar", "1", EntrySide.BOTH);
		final ManifestEntry b = mod("mods/b.jar", "2", EntrySide.BOTH);
		final ManifestEntry serverOnly = mod("mods/s.jar", "3", EntrySide.SERVER_ONLY);

		assertEquals(SyncManifest.computeContentHash(List.of(a, b)), SyncManifest.computeContentHash(List.of(b, a)));
		assertEquals(SyncManifest.computeContentHash(List.of(a, b)), SyncManifest.computeContentHash(List.of(a, b, serverOnly)));
		assertFalse(SyncManifest.computeContentHash(List.of(a)).equals(SyncManifest.computeContentHash(List.of(b))));
	}

	@Test
	void rejectsPathsOutsideManagedFolders() {
		assertThrows(IllegalArgumentException.class, () -> ManifestCodec.fromJson(
				"{\"schemaVersion\":1,\"contentHash\":\"x\",\"mods\":[{\"file\":\"../world/level.dat\",\"sha256\":\"h\"}]}"));
		assertThrows(IllegalArgumentException.class, () -> ManifestCodec.fromJson(
				"{\"schemaVersion\":1,\"contentHash\":\"x\",\"mods\":[{\"file\":\"mods\\\\x.jar\",\"sha256\":\"h\"}]}"));
		assertThrows(JsonParseException.class, () -> ManifestCodec.fromJson("{\"schemaVersion\":99,\"contentHash\":\"x\"}"));
		assertThrows(JsonParseException.class, () -> ManifestCodec.fromJson("{\"schemaVersion\":1,\"mods\":[]}"));
		assertTrue(true);
	}

	@Test
	void serverOnlyEntriesAreNotShipped() {
		assertFalse(new ManifestEntry("lithium", "Lithium", "1", "mods/lithium.jar", "h", 1, "*", EntrySide.SERVER_ONLY).isShipped());
		assertTrue(ManifestEntry.file("config/a.toml", "h", 1).isShipped());
	}
}
