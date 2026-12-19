package dev.gitlink.core.sync;

/** What has to happen to one file to bring the client in line with the server manifest. */
public enum ActionType {
	/** File is missing locally. */
	ADD,
	/** File exists but its SHA-256 differs. */
	UPDATE,
	/** File was previously shipped by GitLink but is no longer in the manifest. */
	REMOVE,
	/** File exists locally with a different hash and was never shipped by GitLink. */
	REPLACE_UNMANAGED
}
