package dev.gitlink.core.sync;

import dev.gitlink.core.manifest.ManifestEntry;

/**
 * @param entry       the manifest entry (may be {@code null} for {@link ActionType#REMOVE})
 * @param currentHash the SHA-256 of the local file, or {@code null} when it does not exist
 */
public record SyncAction(ActionType type, String file, ManifestEntry entry, String currentHash) {

	public boolean isShippedChange() {
		return type != ActionType.REMOVE;
	}

	public boolean requiresRestart() {
		return file.startsWith(TargetFolder.MODS.root() + "/") || type == ActionType.REMOVE;
	}
}
