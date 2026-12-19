package dev.gitlink.core.manifest;

/**
 * One file in a {@link SyncManifest}. {@code file} is a {@code /}-separated path relative to the
 * game directory and always lives in one of the managed folders (see {@code SafePaths}).
 *
 * @param id          mod id for mods, {@code null} for packs and configs
 * @param environment value of {@code environment} in the mod's fabric.mod.json ({@code "*"} by default)
 */
public record ManifestEntry(
		String id,
		String name,
		String version,
		String file,
		String sha256,
		long size,
		String environment,
		EntrySide side) {

	public ManifestEntry {
		if (file == null || file.isBlank()) {
			throw new IllegalArgumentException("file is required");
		}
		if (sha256 == null || sha256.isBlank()) {
			throw new IllegalArgumentException("sha256 is required for " + file);
		}
		if (side == null) {
			side = EntrySide.BOTH;
		}
	}

	/** Entry for a non-mod file (config, resource pack, shader pack). */
	public static ManifestEntry file(String file, String sha256, long size) {
		return new ManifestEntry(null, null, null, file, sha256, size, "*", EntrySide.BOTH);
	}

	public boolean isShipped() {
		return side.isShipped();
	}
}
