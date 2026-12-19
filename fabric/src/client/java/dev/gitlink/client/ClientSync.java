package dev.gitlink.client;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;

import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking.Context;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;

import dev.gitlink.core.git.GitTransportException;
import dev.gitlink.core.sync.ActionType;
import dev.gitlink.core.sync.ClientSynchronizer;
import dev.gitlink.core.sync.LocalState;
import dev.gitlink.core.sync.SyncException;
import dev.gitlink.core.util.GitLinkLog;
import dev.gitlink.net.SyncInfoPayload;

/**
 * Receives {@code gitlink:sync_info} and, when the server's hash differs from the local state,
 * runs the synchronisation on a background thread. The player is told to restart when mods changed.
 */
public final class ClientSync {

	private static final AtomicBoolean SYNCING = new AtomicBoolean(false);

	private ClientSync() {
	}

	public static void onSyncInfo(SyncInfoPayload payload, Context ctx) {
		final Minecraft client = ctx.client();
		if (payload.protocolVersion() > SyncInfoPayload.PROTOCOL_VERSION) {
			chat(client, "[GitLink] 服务器使用的协议版本 " + payload.protocolVersion() + " 高于本客户端 ("
					+ SyncInfoPayload.PROTOCOL_VERSION + ")，请更新 GitLink。");
			return;
		}
		if (payload.contentHash() == null || payload.contentHash().isBlank()) {
			GitLinkLog.info("server has not published anything yet");
			return;
		}

		final ClientConfig config = ClientConfig.get();
		try {
			final String local = LocalState.load(FabricLoader.getInstance().getGameDir()).contentHash();
			if (payload.contentHash().equals(local)) {
				GitLinkLog.info("already up to date (%s)", payload.contentHash().substring(0, 12));
				return;
			}
		} catch (IOException e) {
			GitLinkLog.warn("cannot read local state, syncing anyway: %s", e.getMessage());
		}

		if (!config.enabled) {
			chat(client, "[GitLink] 服务器有 " + describe(payload) + "，但自动同步已在 config/gitlink-client.json 中关闭。");
			return;
		}
		if (!config.autoApply) {
			chat(client, "[GitLink] 服务器有 " + describe(payload) + "。自动应用已关闭，请手动更新。");
			return;
		}
		if (!SYNCING.compareAndSet(false, true)) {
			chat(client, "[GitLink] 正在同步中，请稍候…");
			return;
		}

		chat(client, "[GitLink] 正在同步服务器资源…");
		final Thread thread = new Thread(() -> {
			final String url = config.effectiveUrl(payload.repoUrl());
			final ClientSynchronizer syncer = new ClientSynchronizer(
					FabricLoader.getInstance().getGameDir(), config.repoRoot(), config.keepBackups);
			try {
				final ClientSynchronizer.SyncResult result = syncer.sync(
						new ClientSynchronizer.SyncTarget(url, payload.branch(), payload.contentHash(), config.readToken, config.shallowFetch),
						(stage, percent) -> GitLinkLog.info("[%s] %d%%", stage, percent));
				reportDone(client, result);
			} catch (SyncException | GitTransportException | IOException | RuntimeException e) {
				GitLinkLog.error("sync failed: " + e.getMessage(), e);
				chat(client, "[GitLink] 同步失败: " + e.getMessage() + " 旧文件未被改动，可正常进服。");
			} finally {
				SYNCING.set(false);
			}
		}, "GitLink-Sync");
		thread.setDaemon(true);
		thread.start();
	}

	private static void reportDone(Minecraft client, ClientSynchronizer.SyncResult result) {
		final var plan = result.plan();
		if (result.alreadyCurrent()) {
			chat(client, "[GitLink] 已是最新 (" + result.contentHash().substring(0, 12) + ")");
			return;
		}
		final StringBuilder sb = new StringBuilder("[GitLink] 同步完成: 新增 " + plan.count(ActionType.ADD)
				+ "，更新 " + (plan.count(ActionType.UPDATE) + plan.count(ActionType.REPLACE_UNMANAGED))
				+ "，移除 " + plan.count(ActionType.REMOVE)
				+ " (" + (plan.bytesToDownload() / 1024 / 1024) + " MB)");
		chat(client, sb.toString());
		if (plan.requiresRestart()) {
			chat(client, "[GitLink] 模组有变化，请重启游戏后再进服。");
		} else {
			chat(client, "[GitLink] 仅更新了配置/资源包，无需重启。");
		}
		if (!result.apply().retired().isEmpty()) {
			chat(client, "[GitLink] " + result.apply().retired().size() + " 个被占用的旧文件将在下次启动时清理。");
		}
		if (result.apply().backupDir() != null) {
			GitLinkLog.info("previous versions backed up to %s", result.apply().backupDir());
		}
	}

	private static String describe(SyncInfoPayload payload) {
		return "新的资源快照 " + payload.contentHash().substring(0, Math.min(12, payload.contentHash().length()));
	}

	/** Always from the render thread; the player may have disconnected meanwhile. */
	private static void chat(Minecraft client, String message) {
		client.execute(() -> {
			final LocalPlayer player = client.player;
			if (player != null) {
				player.sendSystemMessage(Component.literal(message));
			}
		});
	}
}
