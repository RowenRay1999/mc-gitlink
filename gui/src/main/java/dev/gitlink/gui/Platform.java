package dev.gitlink.gui;

import java.awt.Desktop;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/** Operating-system specific locations and helpers. */
final class Platform {

	private Platform() {
	}

	static boolean isWindows() {
		return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
	}

	static boolean isMac() {
		return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("mac");
	}

	static String describeOs() {
		return System.getProperty("os.name") + " " + System.getProperty("os.arch");
	}

	/** Where the GUI keeps its own settings (never inside a game instance). */
	static Path configDir() {
		if (isWindows()) {
			final String appData = System.getenv("APPDATA");
			if (appData != null && !appData.isBlank()) {
				return Path.of(appData, "GitLink");
			}
		}
		if (isMac()) {
			return Path.of(System.getProperty("user.home"), "Library", "Application Support", "GitLink");
		}
		final String xdg = System.getenv("XDG_CONFIG_HOME");
		return xdg == null || xdg.isBlank() ? Path.of(System.getProperty("user.home"), ".config", "gitlink")
				: Path.of(xdg, "gitlink");
	}

	/** Where repository working copies (= the download cache) are kept. */
	static Path defaultCacheDir() {
		if (isWindows()) {
			final String local = System.getenv("LOCALAPPDATA");
			if (local != null && !local.isBlank()) {
				return Path.of(local, "GitLink", "cache");
			}
		}
		if (isMac()) {
			return Path.of(System.getProperty("user.home"), "Library", "Caches", "GitLink");
		}
		final String xdg = System.getenv("XDG_CACHE_HOME");
		return xdg == null || xdg.isBlank() ? Path.of(System.getProperty("user.home"), ".cache", "gitlink")
				: Path.of(xdg, "gitlink");
	}

	/** The default ".minecraft" of the official launcher, or {@code null} when it does not exist. */
	static Path defaultInstanceDir() {
		final Path candidate = isMac()
				? Path.of(System.getProperty("user.home"), "Library", "Application Support", "minecraft")
				: Path.of(System.getProperty("user.home"), isWindows() ? "AppData" + File.separator + "Roaming" + File.separator + ".minecraft" : ".minecraft");
		return Files.isDirectory(candidate) ? candidate : null;
	}

	/** Opens the directory in the desktop's file manager; failures are reported to the caller. */
	static void openInFileManager(Path dir) throws Exception {
		if (!Files.isDirectory(dir)) {
			throw new IllegalStateException("目录不存在: " + dir);
		}
		if (!Desktop.isDesktopSupported() || !Desktop.getDesktop().isSupported(Desktop.Action.OPEN)) {
			throw new IllegalStateException("当前系统不支持自动打开目录，请手动打开: " + dir);
		}
		Desktop.getDesktop().open(dir.toFile());
	}
}
