package dev.gitlink;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import net.fabricmc.api.EnvType;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.SharedConstants;

import dev.gitlink.core.util.GitLinkLog;
import dev.gitlink.net.SyncInfoPayload;
import dev.gitlink.server.ServerSync;

/**
 * Common entry point. Runs on both sides; everything server-specific (config/gitlink.json,
 * /gitlink command, publishing) is only wired up on a dedicated server.
 */
public final class GitLink implements ModInitializer {

	public static final String ID = "gitlink";

	private static final Logger LOG = LoggerFactory.getLogger("gitlink");

	private static String version = "?";

	@Override
	public void onInitialize() {
		version = FabricLoader.getInstance().getModContainer(ID)
				.map(c -> c.getMetadata().getVersion().getFriendlyString())
				.orElse("?");

		GitLinkLog.install((level, message, throwable) -> {
			switch (level) {
				case ERROR -> LOG.error(message, throwable);
				case WARN -> LOG.warn(message, throwable);
				default -> LOG.info(message, throwable);
			}
		});

		LOG.info("GitLink {} initialising (Minecraft {}, environment {})", version,
				mcVersion(), FabricLoader.getInstance().getEnvironmentType());

		PayloadTypeRegistry.clientboundPlay().register(SyncInfoPayload.TYPE, SyncInfoPayload.STREAM_CODEC);

		if (FabricLoader.getInstance().getEnvironmentType() == EnvType.SERVER) {
			ServerSync.init();
		}
	}

	public static String version() {
		return version;
	}

	/** Minecraft version string such as {@code 26.4}. */
	public static String mcVersion() {
		return SharedConstants.getCurrentVersion().id();
	}

	public static Logger logger() {
		return LOG;
	}

	public static String id(String path) {
		return ID + ":" + path;
	}
}
