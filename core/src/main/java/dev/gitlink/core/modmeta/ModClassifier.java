package dev.gitlink.core.modmeta;

import java.util.Set;

import dev.gitlink.core.manifest.EntrySide;

/**
 * Decides which server mods clients also need.
 *
 * <p>Almost every mod declares {@code "environment": "*"}, and "has a client entrypoint" does not
 * separate server performance mods from shared ones (lithium has none, krypton has one). The
 * classifier therefore relies on the explicit environment, a built-in list of well-known
 * server-only mods, and administrator overrides. Anything unknown is shipped: an extra mod on the
 * client is usually harmless, a missing one blocks the player from joining.</p>
 */
public final class ModClassifier {

	/** Mods that only make sense on a dedicated server. Lower-case mod ids. */
	public static final Set<String> KNOWN_SERVER_ONLY = Set.of(
			"lithium", "ferritecore", "krypton", "servercore", "chunky", "spark", "starlight",
			"pluto", "alternate-current", "c2me", "vmp-fabric", "noisium", "clumps",
			"structureessentials", "skinrestorer", "litematica-server-paster", "placeholder-api",
			"lazydfu", "cull-leaves", "mobfilter", "chunky-pregenerator", "performant");

	private final Set<String> forceClient;
	private final Set<String> forceServerOnly;

	public ModClassifier(Set<String> forceClient, Set<String> forceServerOnly) {
		this.forceClient = lower(forceClient);
		this.forceServerOnly = lower(forceServerOnly);
	}

	public EntrySide classify(FabricModMetadata meta) {
		final String id = meta.id().toLowerCase(java.util.Locale.ROOT);

		if (forceServerOnly.contains(id)) {
			return EntrySide.SERVER_ONLY;
		}
		if (forceClient.contains(id)) {
			return meta.isClientOnly() ? EntrySide.CLIENT : EntrySide.BOTH;
		}
		if (meta.isServerOnly() || KNOWN_SERVER_ONLY.contains(id)) {
			return EntrySide.SERVER_ONLY;
		}
		if (meta.isClientOnly()) {
			return EntrySide.CLIENT;
		}
		return EntrySide.BOTH;
	}

	private static Set<String> lower(Set<String> in) {
		return in == null ? Set.of() : in.stream().map(s -> s.toLowerCase(java.util.Locale.ROOT)).collect(java.util.stream.Collectors.toUnmodifiableSet());
	}
}
