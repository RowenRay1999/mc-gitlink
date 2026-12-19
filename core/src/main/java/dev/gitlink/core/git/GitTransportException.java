package dev.gitlink.core.git;

/** Wraps JGit/IO failures with a user-facing message. Never carries credentials. */
public class GitTransportException extends Exception {

	public GitTransportException(String message) {
		super(message);
	}

	public GitTransportException(String message, Throwable cause) {
		super(message, cause);
	}

	/** Strips tokens that JGit may embed in exception messages (e.g. {@code https://x-access-token:...@github.com}). */
	public static String sanitize(String message) {
		if (message == null) {
			return "";
		}
		return message.replaceAll("(https?://)[^/@\\s]+@", "$1***@");
	}
}
