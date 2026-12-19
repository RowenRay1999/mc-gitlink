package dev.gitlink.core.sync;

/** Checked exception for all client-side synchronisation failures. */
public class SyncException extends Exception {

	public SyncException(String message) {
		super(message);
	}

	public SyncException(String message, Throwable cause) {
		super(message, cause);
	}
}
