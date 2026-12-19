package dev.gitlink.core.modmeta;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

import dev.gitlink.core.manifest.EntrySide;

class ModClassifierTest {

	private static FabricModMetadata meta(String id, String env) {
		return new FabricModMetadata(id, id, "1.0", env, Set.of("main"), Map.of());
	}

	@Test
	void environmentWinsWhenExplicit() {
		final ModClassifier c = new ModClassifier(Set.of(), Set.of());
		assertEquals(EntrySide.CLIENT, c.classify(meta("minihud", "client")));
		assertEquals(EntrySide.SERVER_ONLY, c.classify(meta("whatever", "server")));
		assertEquals(EntrySide.BOTH, c.classify(meta("jei", "*")));
	}

	@Test
	void knownServerOnlyListAppliesToStarMods() {
		final ModClassifier c = new ModClassifier(Set.of(), Set.of());
		assertEquals(EntrySide.SERVER_ONLY, c.classify(meta("lithium", "*")));
		assertEquals(EntrySide.SERVER_ONLY, c.classify(meta("FerriteCore", "*")));
	}

	@Test
	void adminOverridesBeatEverything() {
		final ModClassifier c = new ModClassifier(Set.of("lithium"), Set.of("jei"));
		assertEquals(EntrySide.BOTH, c.classify(meta("lithium", "*")));
		assertEquals(EntrySide.SERVER_ONLY, c.classify(meta("jei", "*")));
		// forceServerOnly wins over forceClient when both are set
		final ModClassifier both = new ModClassifier(Set.of("x"), Set.of("x"));
		assertEquals(EntrySide.SERVER_ONLY, both.classify(meta("x", "*")));
	}

	@Test
	void metadataParserTakesObjectDepends() {
		final FabricModMetadata m = ModMetadataReader.parse("""
				{"id":"demo","version":"2.0","environment":"*",
				 "entrypoints":{"client":["a"]},
				 "depends":{"fabricloader":">=0.20","minecraft":{"version":"~26.4"}}}
				""").orElseThrow();
		assertEquals("demo", m.id());
		assertEquals("2.0", m.version());
		assertEquals("~26.4", m.depends().get("minecraft"));
		assertEquals(Set.of("client"), m.entrypoints());
		assertEquals(EntrySide.BOTH, new ModClassifier(Set.of(), Set.of()).classify(m));
	}
}
