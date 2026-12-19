package dev.gitlink.client;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;

import net.fabricmc.loader.api.FabricLoader;

import dev.gitlink.core.util.GitLinkLog;

/** Client configuration {@code config/gitlink-client.json}. */
public final class ClientConfig {

	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
	private static final String FILE_NAME = "gitlink-client.json";

	public boolean enabled = true;
	/** false: only tell the player that an update is available, change nothing. */
	public boolean autoApply = true;
	/** Read-only token for private repositories. Never sent by the server. */
	public String readToken = "";
	/** Optional replacement for {@code https://github.com/} in repository URLs (mirrors / proxies). */
	public String mirrorPrefix = "";
	public int keepBackups = 3;
	public boolean shallowFetch = true;
	/** Local clones live here (outside the folders GitLink manages). */
	public String repoDir = ".gitlink/repos";

	private static ClientConfig instance = new ClientConfig();

	public static ClientConfig get() {
		return instance;
	}

	public static Path file() {
		return FabricLoader.getInstance().getConfigDir().resolve(FILE_NAME);
	}

	public static ClientConfig load() throws IOException {
		final Path file = file();
		if (!Files.isRegularFile(file)) {
			Files.createDirectories(file.getParent());
			Files.writeString(file, GSON.toJson(new ClientConfig()), StandardCharsets.UTF_8);
		}
		try {
			final ClientConfig cfg = GSON.fromJson(Files.readString(file, StandardCharsets.UTF_8), ClientConfig.class);
			if (cfg != null) {
				instance = cfg;
			}
		} catch (JsonParseException e) {
			GitLinkLog.warn("config/gitlink-client.json is invalid (%s); using defaults", e.getMessage());
		}
		return instance;
	}

	public Path repoRoot() {
		final Path p = Path.of(repoDir);
		return p.isAbsolute() ? p : FabricLoader.getInstance().getGameDir().resolve(p);
	}

	public String effectiveUrl(String repoUrl) {
		if (mirrorPrefix == null || mirrorPrefix.isBlank()) {
			return repoUrl;
		}
		return repoUrl.replaceFirst("^https://github\\.com/", mirrorPrefix);
	}
}
