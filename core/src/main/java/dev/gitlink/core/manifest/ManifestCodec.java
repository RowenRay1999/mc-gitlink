package dev.gitlink.core.manifest;

import java.io.IOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;

/** (De)serialization of {@link SyncManifest} with the Gson that ships with Minecraft. */
public final class ManifestCodec {

	public static final Gson GSON = new GsonBuilder()
			.setPrettyPrinting()
			.disableHtmlEscaping()
			.create();

	private ManifestCodec() {
	}

	public static String toJson(SyncManifest manifest) {
		return GSON.toJson(manifest);
	}

	public static SyncManifest fromJson(String json) {
		final SyncManifest manifest = GSON.fromJson(json, SyncManifest.class);
		if (manifest == null) {
			throw new JsonParseException("empty manifest");
		}
		if (manifest.schemaVersion() > SyncManifest.SCHEMA_VERSION) {
			throw new JsonParseException("manifest schema " + manifest.schemaVersion()
					+ " is newer than supported " + SyncManifest.SCHEMA_VERSION);
		}
		// Validate every path up front so a malformed manifest can never reach the file system.
		manifest.allEntries().forEach(entry -> dev.gitlink.core.util.SafePaths.validateRelative(entry.file()));
		if (manifest.contentHash() == null || manifest.contentHash().isBlank()) {
			throw new JsonParseException("manifest has no contentHash");
		}
		return manifest;
	}

	public static void write(SyncManifest manifest, Path file) throws IOException {
		Files.createDirectories(file.getParent());
		try (Writer writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
			writer.write(toJson(manifest));
		}
	}

	public static SyncManifest read(Path file) throws IOException {
		return fromJson(Files.readString(file, StandardCharsets.UTF_8));
	}

	/** Reads and parses a manifest, throwing a descriptive exception when it is missing or broken. */
	public static SyncManifest readOrThrow(Path file) throws IOException {
		if (!Files.isRegularFile(file)) {
			throw new IOException("manifest not found: " + file);
		}
		try {
			return read(file);
		} catch (JsonParseException e) {
			throw new IOException("invalid manifest " + file + ": " + e.getMessage(), e);
		}
	}
}
