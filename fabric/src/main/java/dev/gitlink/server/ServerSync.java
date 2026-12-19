package dev.gitlink.server;

import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.modprotocol.v1.ModProtocolRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;

import dev.gitlink.GitLink;
import dev.gitlink.GitLinkConfig;
import dev.gitlink.core.git.GitTransportException;
import dev.gitlink.core.manifest.ManifestCodec;
import dev.gitlink.core.manifest.SyncManifest;
import dev.gitlink.core.publish.ManifestBuilder;
import dev.gitlink.core.publish.Publisher;
import dev.gitlink.core.util.GitLinkLog;
import dev.gitlink.net.SyncInfoPayload;

/**
 * Server side: announces the current manifest on join, reminds players without GitLink,
 * and runs {@code /gitlink publish} off the server thread.
 */
public final class ServerSync {

	/** Sent while no manifest has been published yet; clients treat it as "nothing to sync". */
	public static final String EMPTY_HASH = "";

	private static final AtomicBoolean PUBLISHING = new AtomicBoolean(false);

	private static GitLinkConfig config;
	private static volatile SyncInfoPayload current;
	private static volatile String lastPublishSummary = "not published yet";
	private static Publisher publisher;

	private ServerSync() {
	}

	public static GitLinkConfig config() {
		return config;
	}

	/** The payload every joining client receives; {@code contentHash} is empty until the first publish. */
	public static SyncInfoPayload currentPayload() {
		return current;
	}

	public static String lastPublishSummary() {
		return lastPublishSummary;
	}

	public static boolean isPublishing() {
		return PUBLISHING.get();
	}

	public static void init() {
		try {
			config = GitLinkConfig.load();
		} catch (IOException e) {
			GitLinkLog.error("cannot read config/gitlink.json; using defaults", e);
			config = new GitLinkConfig();
		}
		if (!config.isConfigured()) {
			GitLinkLog.warn("repoUrl is not set in config/gitlink.json - nothing will be published until it is");
		}
		if (config.requireClient) {
			ModProtocolRegistry.register(Identifier.fromNamespaceAndPath(GitLink.ID, GitLink.ID), "GitLink",
					GitLink.version(), ">=" + GitLink.version(), "");
			GitLinkLog.info("clients without GitLink >= {} will be rejected at login", GitLink.version());
		}

		ServerLifecycleEvents.SERVER_STARTED.register(ServerSync::onServerStarted);
		ServerPlayConnectionEvents.JOIN.register(ServerSync::onJoin);
		ServerTickEvents.END_SERVER_TICK.register(ServerSync::onEndTick);
		GitLinkCommand.register();
	}

	private static void onServerStarted(MinecraftServer server) {
		if (!config.isConfigured()) {
			return;
		}
		final Publisher p = publisher();
		final var previous = readManifest();
		current = toPayload(previous);
		if (previous != null) {
			GitLinkLog.info("current distribution: %d shipped files, hash %s", previous.shippedEntries().count(), shortHash(previous.contentHash()));
		} else {
			GitLinkLog.info("no manifest in the local working copy yet - run /gitlink publish");
		}
		if (config.autoPublishOnStart) {
			publishAsync(server);
		}
	}

	private static void onJoin(ServerGamePacketListenerImpl listener, net.fabricmc.fabric.api.networking.v1.PacketSender sender, MinecraftServer server) {
		if (!config.isConfigured()) {
			return;
		}
		if (ServerPlayNetworking.canSend(listener, SyncInfoPayload.TYPE)) {
			sender.sendPacket(current);
			return;
		}
		if (config.remindMissingClient) {
			remind(listener.getPlayer());
		}
	}

	/** Repeats the "install GitLink" hint for players whose client did not declare the receiver. */
	private static void onEndTick(MinecraftServer server) {
		if (!config.remindMissingClient || !config.isConfigured() || config.remindIntervalSeconds <= 0) {
			return;
		}
		final int intervalTicks = config.remindIntervalSeconds * 20;
		final int tick = server.getTickCount();
		if (tick % intervalTicks != 0 || tick == 0) {
			return;
		}
		for (ServerPlayer player : server.getPlayerList().getPlayers()) {
			if (player.connection != null && !ServerPlayNetworking.canSend(player.connection, SyncInfoPayload.TYPE)) {
				remind(player);
			}
		}
	}

	private static void remind(ServerPlayer player) {
		player.sendSystemMessage(Component.literal("[GitLink] 本服务器通过 GitLink 自动同步模组/资源包，当前客户端未安装。"));
		player.sendSystemMessage(Component.literal("[GitLink] 下载: https://github.com/mc-gitlink/gitlink/releases  (提示可在 config/gitlink.json 关闭)"));
	}

	private static Publisher publisher() {
		if (publisher == null) {
			publisher = new Publisher(FabricLoader.getInstance().getGameDir(), config.repoDir(), config.publishSettings(), config.history());
		}
		return publisher;
	}

	public static SyncManifest readManifest() {
		try {
			return ManifestCodec.read(config.repoDir().resolve(SyncManifest.FILE_NAME));
		} catch (IOException | RuntimeException e) {
			return null;
		}
	}

	/** Builds the manifest from the game directory without touching git (used by {@code /gitlink check}). */
	public static ManifestBuilder.Built preview() throws IOException {
		return publisher().preview(GitLink.version(), GitLink.mcVersion(),
				FabricLoader.getInstance().getModContainer("fabricloader")
						.map(c -> c.getMetadata().getVersion().getFriendlyString()).orElse("?"));
	}

	/** Runs a full publish on a background thread. Safe to call from the server thread. */
	public static void publishAsync(MinecraftServer server) {
		if (!config.isConfigured()) {
			GitLinkLog.warn("cannot publish: repoUrl is not configured");
			return;
		}
		if (!PUBLISHING.compareAndSet(false, true)) {
			GitLinkLog.warn("a publish is already running");
			return;
		}
		final Thread thread = new Thread(() -> {
			try {
				final Publisher.PublishResult result = publisher().publish(GitLink.version(),
						GitLink.mcVersion(),
						FabricLoader.getInstance().getModContainer("fabricloader")
								.map(c -> c.getMetadata().getVersion().getFriendlyString()).orElse("?"),
						config.repoUrl, config.branch, config.resolveToken());
				final SyncManifest manifest = readManifest();
				current = toPayload(manifest);
				lastPublishSummary = (result.changed() ? "published " : "unchanged ") + shortHash(result.contentHash())
						+ " (" + (manifest == null ? 0 : manifest.shippedEntries().count()) + " files)"
						+ (result.commitId() == null ? "" : " commit " + result.commitId().substring(0, 12));
				GitLinkLog.info("publish finished: %s", lastPublishSummary);
				result.warnings().forEach(w -> GitLinkLog.warn("publish: %s", w));
				if (!result.warnings().isEmpty()) {
					lastPublishSummary += ", " + result.warnings().size() + " warning(s) - see log";
				}
			} catch (IOException | GitTransportException | RuntimeException e) {
				lastPublishSummary = "failed: " + e.getMessage();
				GitLinkLog.error("publish failed: " + e.getMessage(), e);
			} finally {
				PUBLISHING.set(false);
			}
		}, "GitLink-Publisher");
		thread.setDaemon(true);
		thread.start();
	}

	private static SyncInfoPayload toPayload(SyncManifest manifest) {
		return new SyncInfoPayload(SyncInfoPayload.PROTOCOL_VERSION, config.repoUrl, config.branch,
				manifest == null ? EMPTY_HASH : manifest.contentHash(),
				GitLink.mcVersion(), GitLink.version(), config.requireClient);
	}

	public static String shortHash(String hash) {
		if (hash == null || hash.isBlank()) {
			return "(none)";
		}
		return hash.substring(0, Math.min(12, hash.length()));
	}

	/** Multi-line status for {@code /gitlink status}. */
	public static List<String> statusLines() {
		final SyncManifest m = readManifest();
		final long shipped = m == null ? 0 : m.shippedEntries().count();
		final long bytes = m == null ? 0 : m.shippedEntries().mapToLong(e -> e.size()).sum();
		final boolean repoExists = Files.isDirectory(config.repoDir().resolve(".git"));
		return List.of(
				"GitLink " + GitLink.version() + "  |  publishing: " + (isPublishing() ? "yes" : "no"),
				"repo: " + (config.isConfigured() ? config.repoUrl + " (" + config.branch + ", " + config.history().name().toLowerCase(Locale.ROOT) + ")" : "NOT CONFIGURED"),
				"local working copy: " + (repoExists ? "ready" : "not initialised"),
				"shipped: " + shipped + " files, " + (bytes / 1024 / 1024) + " MB, hash " + (m == null ? "(none)" : shortHash(m.contentHash())),
				"clients: " + (config.requireClient ? "GitLink required" : "GitLink optional") + ", reminders " + (config.remindMissingClient ? "on" : "off"),
				"last publish: " + lastPublishSummary);
	}
}
