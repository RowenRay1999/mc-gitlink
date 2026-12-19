package dev.gitlink.core.hashing;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** SHA-1 / SHA-256 helpers. Hashes are lowercase hex. */
public final class Hashing {

	private static final int BUFFER_SIZE = 64 * 1024;

	private Hashing() {
	}

	public static String sha256(Path file) throws IOException {
		return digest("SHA-256", file);
	}

	public static String sha1(Path file) throws IOException {
		return digest("SHA-1", file);
	}

	/** SHA-256 of an arbitrary string, used for manifest content hashes and server keys. */
	public static String sha256(String text) {
		try {
			return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException("JVM without SHA-256", e);
		}
	}

	public static String sha256(InputStream in) throws IOException {
		return digestStream("SHA-256", in);
	}

	private static String digest(String algorithm, Path file) throws IOException {
		try (InputStream in = Files.newInputStream(file)) {
			return digestStream(algorithm, in);
		}
	}

	private static String digestStream(String algorithm, InputStream in) throws IOException {
		try {
			final MessageDigest md = MessageDigest.getInstance(algorithm);
			final byte[] buffer = new byte[BUFFER_SIZE];
			int read;
			while ((read = in.read(buffer)) >= 0) {
				md.update(buffer, 0, read);
			}
			return HexFormat.of().formatHex(md.digest());
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException("JVM without " + algorithm, e);
		}
	}
}
