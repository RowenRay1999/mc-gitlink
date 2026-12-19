package dev.gitlink.gui;

import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

import javax.imageio.ImageIO;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;

import dev.gitlink.core.util.GitLinkLog;

/** Entry point of the standalone client. */
public final class GitLinkGui {

	private GitLinkGui() {
	}

	public static String version() {
		final String v = GitLinkGui.class.getPackage().getImplementationVersion();
		return v == null || v.isBlank() ? "dev" : v;
	}

	public static void main(String[] args) {
		try {
			run(args);
		} catch (Throwable t) {
			reportFatal(t);
			System.exit(1);
		}
	}

	/**
	 * Last resort: when launched through javaw there is no console, so an uncaught exception would
	 * vanish silently. Show what happened and keep the full trace in error.log next to the config.
	 */
	private static void reportFatal(Throwable t) {
		// Also print to stderr: harmless under javaw (no console) and useful when started from a shell.
		t.printStackTrace();
		final Throwable root = t instanceof java.lang.reflect.InvocationTargetException && t.getCause() != null ? t.getCause() : t;
		Path logFile = Platform.configDir().resolve("error.log");
		final StringBuilder sb = new StringBuilder();
		sb.append("GitLink GUI ").append(version()).append(" failed to start\n");
		sb.append("Java ").append(System.getProperty("java.version")).append(" @ ").append(System.getProperty("java.home")).append('\n');
		sb.append("OS   ").append(Platform.describeOs()).append("\n\n");
		final java.io.StringWriter sw = new java.io.StringWriter();
		t.printStackTrace(new java.io.PrintWriter(sw));
		sb.append(sw);
		boolean written = false;
		// Config folder first, then the folder of the jar, then the temp folder: one of them is writable.
		for (Path dir : Arrays.asList(Platform.configDir(), Path.of(System.getProperty("user.dir", ".")),
				Path.of(System.getProperty("java.io.tmpdir")))) {
			try {
				Files.createDirectories(dir);
				logFile = dir.resolve("error.log");
				Files.writeString(logFile, sb.toString());
				written = true;
				break;
			} catch (Exception ignore) {
				// try the next location
			}
		}
		try {
			javax.swing.JOptionPane.showMessageDialog(null,
					"GitLink 无法启动：\n" + root + "\n\n" + (written ? "详细信息已写入：\n" + logFile : "详细信息见命令行输出。"),
					"GitLink", javax.swing.JOptionPane.ERROR_MESSAGE);
		} catch (Throwable ignore) {
			// no display at all: the log file / stderr is the only trace
		}
	}

	private static void run(String[] args) throws Exception {
		// JGit logs through SLF4J; keep its chatter out of the console unless something is wrong.
		System.setProperty("org.slf4j.simpleLogger.defaultLogLevel", "warn");
		System.setProperty("org.slf4j.simpleLogger.showDateTime", "true");
		System.setProperty("org.slf4j.simpleLogger.dateTimeFormat", "HH:mm:ss");

		Path screenshot = null;
		boolean demo = false;
		for (int i = 0; i < args.length; i++) {
			switch (args[i]) {
				case "--screenshot" -> screenshot = Path.of(args[++i]);
				case "--demo" -> demo = true;
				case "--help", "-h" -> {
					System.out.println("GitLink GUI " + version());
					System.out.println("用法: java -jar GitLink.jar [--screenshot <file.png> [--demo]]");
					return;
				}
				default -> {
					System.err.println("未知参数: " + args[i] + "  (可用参数: " + Arrays.toString(new String[] { "--screenshot", "--demo", "--help" }) + ")");
					return;
				}
			}
		}

		final Path shotFile = screenshot;
		final boolean demoMode = demo;
		UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
		SwingUtilities.invokeAndWait(() -> {
			GuiConfig config = GuiConfig.defaults();
			Exception configError = null;
			try {
				config = GuiConfig.load();
			} catch (Exception e) {
				configError = e;
			}
			final MainFrame frame = new MainFrame(config, configError);
			GitLinkLog.install(frame.logBackend());
			if (shotFile != null) {
				try {
					frame.capture(shotFile, demoMode);
				} catch (Exception e) {
					e.printStackTrace();
					System.exit(2);
				}
			} else {
				frame.setVisible(true);
			}
		});
	}
}
