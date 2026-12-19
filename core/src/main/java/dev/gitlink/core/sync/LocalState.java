package dev.gitlink.core.sync;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * What GitLink itself put on this client. {@code .gitlink/managed.json} is the single source of
 * truth for "which files may GitLink overwrite or delete": anything not listed is untouchable.
 *
 * @param contentHash the manifest content hash the client was last brought to
 * @param files       repository-relative path to the SHA-256 GitLink wrote
 */
public record LocalState(String contentHash, Map<String, String> files) {

	public static final String STATE_DIR = ".gitlink";
	public static final String FILE_NAME = "managed.json";

	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

	public static Path stateFile(Path gameDir) {
		return gameDir.resolve(STATE_DIR).resolve(FILE_NAME);
	}

	public static LocalState empty() {
		return new LocalState(null, Map.of());
	}

	public boolean isEmpty() {
		return files.isEmpty();
	}

	public static LocalState load(Path gameDir) throws IOException {
		final Path file = stateFile(gameDir);
		if (!Files.isRegularFile(file)) {
			return empty();
		}
		final JsonObject root = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject();
		final String hash = root.has("contentHash") && !root.get("contentHash").isJsonNull() ? root.get("contentHash").getAsString() : null;
		final Map<String, String> files = new LinkedHashMap<>();
		if (root.has("files") && root.get("files").isJsonObject()) {
			for (Map.Entry<String, com.google.gson.JsonElement> e : root.getAsJsonObject("files").entrySet()) {
				files.put(e.getKey(), e.getValue().getAsString());
			}
		}
		return new LocalState(hash, Map.copyOf(files));
	}

	public void save(Path gameDir) throws IOException {
		final Path file = stateFile(gameDir);
		Files.createDirectories(file.getParent());
		Files.writeString(file, GSON.toJson(this), StandardCharsets.UTF_8);
	}
}
