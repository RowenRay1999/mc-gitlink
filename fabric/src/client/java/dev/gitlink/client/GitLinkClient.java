package dev.gitlink.client;

import java.io.IOException;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;

import dev.gitlink.core.sync.FileApplier;
import dev.gitlink.core.util.GitLinkLog;
import dev.gitlink.net.SyncInfoPayload;

/** Client entry point: config, start-up clean-up of retired files, receiver registration. */
public final class GitLinkClient implements ClientModInitializer {

	@Override
	public void onInitializeClient() {
		GitLinkLog.info("GitLink client ready (Minecraft {})", dev.gitlink.GitLink.mcVersion());
		try {
			ClientConfig.load();
		} catch (IOException e) {
			GitLinkLog.error("cannot read config/gitlink-client.json; using defaults", e);
		}
		final int removed = FileApplier.cleanupLeftovers(net.fabricmc.loader.api.FabricLoader.getInstance().getGameDir());
		if (removed > 0) {
			GitLinkLog.info("cleaned up %d file(s) left over from the last sync", removed);
		}
		ClientPlayNetworking.registerGlobalReceiver(SyncInfoPayload.TYPE, ClientSync::onSyncInfo);
	}
}
