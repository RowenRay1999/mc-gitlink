package dev.gitlink.core.util;

import java.util.Arrays;

/**
 * Minimal logging facade for the core module. The Fabric mod installs an SLF4J backend at
 * startup; unit tests and standalone tools fall back to stdout/stderr.
 */
public final class GitLinkLog {

	@FunctionalInterface
	public interface Backend {
		void log(Level level, String message, Throwable throwable);
	}

	public enum Level { INFO, WARN, ERROR }

	private static volatile Backend backend = (level, message, throwable) -> {
		final String line = "[GitLink] [" + level + "] " + message;
		switch (level) {
			case ERROR -> System.err.println(line);
			case WARN -> System.err.println(line);
			default -> System.out.println(line);
		}
		if (throwable != null) {
			throwable.printStackTrace(level == Level.INFO ? System.out : System.err);
		}
	};

	private GitLinkLog() {
	}

	public static void install(Backend newBackend) {
		backend = newBackend;
	}

	public static void info(String message) {
		backend.log(Level.INFO, message, null);
	}

	public static void info(String format, Object... args) {
		backend.log(Level.INFO, format(format, args), null);
	}

	public static void warn(String message) {
		backend.log(Level.WARN, message, null);
	}

	public static void warn(String format, Object... args) {
		backend.log(Level.WARN, format(format, args), null);
	}

	public static void warn(String message, Throwable throwable) {
		backend.log(Level.WARN, message, throwable);
	}

	public static void error(String message, Throwable throwable) {
		backend.log(Level.ERROR, message, throwable);
	}

	private static String format(String format, Object... args) {
		if (args == null || args.length == 0) {
			return format;
		}
		try {
			return String.format(java.util.Locale.ROOT, format, Arrays.stream(args)
					.map(a -> a instanceof Throwable t ? t.toString() : a)
					.toArray());
		} catch (RuntimeException e) {
			return format + " " + Arrays.toString(args);
		}
	}
}
