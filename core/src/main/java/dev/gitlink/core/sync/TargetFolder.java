package dev.gitlink.core.sync;

/**
 * The game folder a managed file belongs to. Only these folders are ever touched by GitLink;
 * {@link #root()} must be one of {@code SafePaths.MANAGED_ROOTS}.
 */
public enum TargetFolder {
	MODS("mods"),
	CONFIG("config"),
	RESOURCEPACKS("resourcepacks"),
	SHADERPACKS("shaderpacks");

	private final String root;

	TargetFolder(String root) {
		this.root = root;
	}

	public String root() {
		return root;
	}

	public static TargetFolder ofRoot(String root) {
		for (TargetFolder f : values()) {
			if (f.root.equals(root)) {
				return f;
			}
		}
		throw new IllegalArgumentException("not a managed folder: " + root);
	}
}
