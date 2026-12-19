package dev.gitlink.core.modmeta;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Reads {@code fabric.mod.json} directly from a mod jar without loading it. */
public final class ModMetadataReader {

	public static final String METADATA_PATH = "fabric.mod.json";

	private ModMetadataReader() {
	}

	/**
	 * @return the metadata, or empty if the jar has no readable {@code fabric.mod.json}
	 *         (not a Fabric mod, or a Jar-in-Jar container)
	 */
	public static Optional<FabricModMetadata> read(Path jar) throws IOException {
		if (!Files.isRegularFile(jar)) {
			return Optional.empty();
		}
		try (ZipFile zip = new ZipFile(jar.toFile())) {
			final ZipEntry entry = zip.getEntry(METADATA_PATH);
			if (entry == null) {
				return Optional.empty();
			}
			try (InputStream in = zip.getInputStream(entry)) {
				final String json = new String(in.readAllBytes(), StandardCharsets.UTF_8);
				return parse(json);
			}
		}
	}

	public static Optional<FabricModMetadata> parse(String json) {
		final JsonElement root;
		try {
			root = JsonParser.parseString(json);
		} catch (RuntimeException e) {
			return Optional.empty();
		}
		if (!root.isJsonObject()) {
			return Optional.empty();
		}
		final JsonObject obj = root.getAsJsonObject();
		final String id = string(obj, "id");
		if (id == null) {
			return Optional.empty();
		}

		final Set<String> entrypoints = new LinkedHashSet<>();
		final JsonElement eps = obj.get("entrypoints");
		if (eps != null && eps.isJsonObject()) {
			eps.getAsJsonObject().keySet().forEach(entrypoints::add);
		}

		final Map<String, String> depends = new LinkedHashMap<>();
		final JsonElement deps = obj.get("depends");
		if (deps != null && deps.isJsonObject()) {
			for (Map.Entry<String, JsonElement> e : deps.getAsJsonObject().entrySet()) {
				if (e.getValue().isJsonPrimitive()) {
					depends.put(e.getKey(), e.getValue().getAsString());
				} else if (e.getValue().isJsonObject() && e.getValue().getAsJsonObject().has("version")) {
					depends.put(e.getKey(), e.getValue().getAsJsonObject().get("version").getAsString());
				}
			}
		}

		final String environment = string(obj, "environment");
		return Optional.of(new FabricModMetadata(
				id,
				orDefault(string(obj, "name"), id),
				orDefault(string(obj, "version"), "?"),
				orDefault(environment, "*"),
				Collections.unmodifiableSet(entrypoints),
				Collections.unmodifiableMap(depends)));
	}

	private static String string(JsonObject obj, String key) {
		final JsonElement el = obj.get(key);
		return el != null && el.isJsonPrimitive() ? el.getAsString() : null;
	}

	private static String orDefault(String value, String fallback) {
		return value == null || value.isBlank() ? fallback : value;
	}
}
