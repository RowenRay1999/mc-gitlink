package dev.gitlink.gui;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;

/**
 * Everything the GUI needs to remember between starts, stored as pretty-printed JSON in
 * {@link #file()}. The token is only written when the user asked for it ({@link #rememberToken}).
 */
public final class GuiConfig {

	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

	public String repoUrl = "";
	public String branch = "dist";
	public String instanceDir = "";
	public String cacheDir = "";
	public boolean rememberToken = false;
	public String token = "";
	/** Optional: pin the snapshot the server announced (shown by {@code /gitlink status}); empty = trust the repository. */
	public String expectedContentHash = "";
	public int keepBackups = 3;

	public static Path file() {
		return Platform.configDir().resolve("gui.json");
	}

	public static GuiConfig defaults() {
		return new GuiConfig();
	}

	public static GuiConfig load() throws IOException {
		final Path file = file();
		if (!Files.isRegularFile(file)) {
			return defaults();
		}
		try {
			final GuiConfig loaded = GSON.fromJson(Files.readString(file, StandardCharsets.UTF_8), GuiConfig.class);
			if (loaded == null) {
				return defaults();
			}
			if (loaded.keepBackups < 1) {
				loaded.keepBackups = 3;
			}
			return loaded;
		} catch (JsonParseException e) {
			throw new IOException("配置文件不是合法的 JSON: " + file + " (" + e.getMessage() + ")", e);
		}
	}

	public void save() throws IOException {
		final Path file = file();
		Files.createDirectories(file.getParent());
		Files.writeString(file, GSON.toJson(this), StandardCharsets.UTF_8);
	}

	public GuiConfig copy() {
		final GuiConfig c = new GuiConfig();
		c.repoUrl = repoUrl;
		c.branch = branch;
		c.instanceDir = instanceDir;
		c.cacheDir = cacheDir;
		c.rememberToken = rememberToken;
		c.token = token;
		c.expectedContentHash = expectedContentHash;
		c.keepBackups = keepBackups;
		return c;
	}

	/** Returns a copy that is safe to write to disk: the token is dropped unless the user wants it remembered. */
	public GuiConfig forSaving() {
		final GuiConfig c = copy();
		if (!c.rememberToken) {
			c.token = "";
		}
		return c;
	}
}
