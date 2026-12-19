package dev.gitlink;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;

import net.fabricmc.loader.api.FabricLoader;

import dev.gitlink.core.publish.ManifestBuilder.PublishSettings;
import dev.gitlink.core.publish.Publisher.HistoryMode;

/**
 * Server configuration {@code config/gitlink.json}. Plain Gson POJO: unknown keys are ignored and
 * missing keys fall back to the defaults, so the file can be edited by hand after an upgrade.
 */
public final class GitLinkConfig {

	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
	private static final String FILE_NAME = "gitlink.json";

	public String repoUrl = "";
	public String branch = "dist";
	public String tokenFile = "config/gitlink/token";
	public boolean requireClient = false;
	public boolean remindMissingClient = true;
	public int remindIntervalSeconds = 30;
	public String historyMode = "SNAPSHOT";
	public boolean syncConfigs = true;
	public List<String> configIgnores = new ArrayList<>(List.of("servercore/*", "chunky/*", "skinrestorer/*", "pingwheel.server.json"));
	public boolean syncResourcepacks = true;
	public boolean syncShaderpacks = true;
	public List<String> modIgnores = new ArrayList<>();
	public List<String> forceClient = new ArrayList<>();
	public List<String> forceServerOnly = new ArrayList<>();
	public boolean autoPublishOnStart = false;
	/** Local working copy of the distribution repository; kept outside the managed folders. */
	public String repoDir = ".gitlink/repo";

	public static Path file() {
		return FabricLoader.getInstance().getConfigDir().resolve(FILE_NAME);
	}

	/** Loads the config, writing the defaults first when the file does not exist yet. */
	public static GitLinkConfig load() throws IOException {
		final Path file = file();
		if (!Files.isRegularFile(file)) {
			Files.createDirectories(file.getParent());
			Files.writeString(file, GSON.toJson(new GitLinkConfig()), StandardCharsets.UTF_8);
		}
		try {
			final GitLinkConfig cfg = GSON.fromJson(Files.readString(file, StandardCharsets.UTF_8), GitLinkConfig.class);
			if (cfg == null) {
				throw new JsonParseException("empty config");
			}
			return cfg;
		} catch (JsonParseException e) {
			GitLink.logger().warn("config/gitlink.json is invalid ({}); using defaults", e.getMessage());
			return new GitLinkConfig();
		}
	}

	public boolean isConfigured() {
		return repoUrl != null && !repoUrl.isBlank();
	}

	public Path repoDir() {
		final Path p = Path.of(repoDir);
		return p.isAbsolute() ? p : FabricLoader.getInstance().getGameDir().resolve(p);
	}

	public HistoryMode history() {
		return "APPEND".equalsIgnoreCase(historyMode) ? HistoryMode.APPEND : HistoryMode.SNAPSHOT;
	}

	/** Push token: environment variable {@code GITLINK_TOKEN} wins over the token file. Never logged. */
	public String resolveToken() {
		final String env = System.getenv("GITLINK_TOKEN");
		if (env != null && !env.isBlank()) {
			return env.trim();
		}
		if (tokenFile == null || tokenFile.isBlank()) {
			return null;
		}
		final Path file = FabricLoader.getInstance().getGameDir().resolve(tokenFile);
		try {
			final String token = Files.readString(file, StandardCharsets.UTF_8).trim();
			return token.isEmpty() ? null : token;
		} catch (IOException e) {
			return null;
		}
	}

	public PublishSettings publishSettings() {
		return new PublishSettings(syncConfigs, configIgnores, syncResourcepacks, syncShaderpacks,
				modIgnores, Set.copyOf(forceClient), Set.copyOf(forceServerOnly));
	}
}
