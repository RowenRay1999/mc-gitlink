package dev.gitlink.core.util;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Set;

/**
 * Path validation for everything that crosses the trust boundary (manifest entries written on
 * the server, consumed on the client). Only the four managed top-level folders are allowed and
 * the resulting path must stay inside the base directory.
 */
public final class SafePaths {

	/** Top-level folders (relative to the game directory) that GitLink is allowed to touch. */
	public static final Set<String> MANAGED_ROOTS = Set.of("mods", "config", "resourcepacks", "shaderpacks");

	/** Suffix used to retire files that Windows still has open; cleaned up on the next start. */
	public static final String RETIRED_SUFFIX = ".gitlink-old";

	private SafePaths() {
	}

	/**
	 * Validates a repository-relative, {@code /}-separated path such as {@code mods/jei-26.4.jar}.
	 *
	 * @throws IllegalArgumentException if the path is absolute, escapes the root, uses backslashes
	 *                                  or does not start with one of the managed folders
	 */
	public static Path validateRelative(String relative) {
		if (relative == null || relative.isBlank()) {
			throw new IllegalArgumentException("empty path");
		}
		if (relative.indexOf('\\') >= 0 || relative.indexOf(':') >= 0) {
			throw new IllegalArgumentException("illegal path separator in " + relative);
		}
		if (relative.startsWith("/")) {
			throw new IllegalArgumentException("absolute path not allowed: " + relative);
		}

		final Path normalized;
		try {
			normalized = Path.of(relative).normalize();
		} catch (InvalidPathException e) {
			throw new IllegalArgumentException("invalid path " + relative, e);
		}
		if (normalized.isAbsolute() || normalized.getNameCount() == 0) {
			throw new IllegalArgumentException("absolute path not allowed: " + relative);
		}
		for (Path segment : normalized) {
			if (segment.toString().equals("..")) {
				throw new IllegalArgumentException("path escapes root: " + relative);
			}
		}
		if (!MANAGED_ROOTS.contains(normalized.getName(0).toString())) {
			throw new IllegalArgumentException("path outside managed folders: " + relative);
		}
		return normalized;
	}

	/** Resolves {@code relative} under {@code base} after validation; always returns a path inside {@code base}. */
	public static Path resolveUnder(Path base, String relative) {
		final Path validated = validateRelative(relative);
		final Path target = base.resolve(validated).normalize();
		if (!target.startsWith(base.toAbsolutePath().normalize()) && !target.startsWith(base)) {
			throw new IllegalArgumentException("path escapes base directory: " + relative);
		}
		return target;
	}

	/** Converts a path to the {@code /}-separated string used in manifests (independent of host OS). */
	public static String toRepoString(Path path) {
		StringBuilder sb = new StringBuilder();
		for (Path segment : path) {
			if (!sb.isEmpty()) {
				sb.append('/');
			}
			sb.append(segment);
		}
		return sb.toString();
	}
}
