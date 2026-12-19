package dev.gitlink.core.manifest;

/** Where a mod has to be installed. Decided on the server by {@code ModClassifier}. */
public enum EntrySide {
	/** Needed on both sides (or unknown): shipped to clients. */
	BOTH,
	/** Declared client-only by its metadata but present on the server: shipped to clients. */
	CLIENT,
	/** Server-only (performance, admin, chunk pregeneration...): never shipped. */
	SERVER_ONLY;

	public boolean isShipped() {
		return this != SERVER_ONLY;
	}
}
