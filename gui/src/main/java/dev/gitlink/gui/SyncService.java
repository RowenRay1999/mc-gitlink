package dev.gitlink.gui;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import dev.gitlink.core.git.GitTransportException;
import dev.gitlink.core.sync.ApplyResult;
import dev.gitlink.core.sync.ClientSynchronizer;
import dev.gitlink.core.sync.ClientSynchronizer.Prepared;
import dev.gitlink.core.sync.ClientSynchronizer.ProgressListener;
import dev.gitlink.core.sync.ClientSynchronizer.SyncTarget;
import dev.gitlink.core.sync.FileApplier;
import dev.gitlink.core.sync.LocalState;
import dev.gitlink.core.sync.SyncException;

/**
 * The GUI's use of the sync engine: fetch + verify + plan first, let the user look at the plan,
 * then apply. The repository is the trust anchor here (the user configured it), so no server
 * hash is involved unless the user pinned one ({@code expectedContentHash}).
 */
public final class SyncService {

	/** Asked between "plan" and "apply"; return {@code false} to leave the instance untouched. */
	@FunctionalInterface
	public interface ConfirmHandler {
		boolean confirm(Prepared prepared);
	}

	/**
	 * @param applied  the plan was applied to the instance
	 * @param cancelled the user refused the plan
	 */
	public record Outcome(Prepared prepared, ApplyResult apply, boolean applied, boolean cancelled) {

		public boolean alreadyCurrent() {
			return prepared.alreadyCurrent();
		}
	}

	private final Path instanceDir;
	private final ClientSynchronizer synchronizer;

	public SyncService(Path instanceDir, Path cacheRoot, int keepBackups) {
		this.instanceDir = instanceDir;
		this.synchronizer = new ClientSynchronizer(instanceDir, cacheRoot, keepBackups);
	}

	public Path instanceDir() {
		return instanceDir;
	}

	/** The working copy inside the cache that belongs to {@code repoUrl}. */
	public Path repoDirFor(String repoUrl) {
		return synchronizer.repoDirFor(repoUrl);
	}

	public LocalState localState() throws IOException {
		return LocalState.load(instanceDir);
	}

	/**
	 * Fetches the repository into the cache, verifies it and computes the plan. Nothing in the
	 * instance changes apart from removing files retired by an earlier run (if the game is closed).
	 */
	public Prepared prepare(String repoUrl, String branch, String token, String expectedContentHash, ProgressListener progress)
			throws SyncException, GitTransportException, IOException {
		final int removed = FileApplier.cleanupLeftovers(instanceDir);
		if (removed > 0) {
			progress.update("cleanup", removed);
		}
		return synchronizer.prepare(
				new SyncTarget(repoUrl, branch, blankToNull(expectedContentHash), blankToNull(token), true), progress);
	}

	/** Applies the plan after the handler agreed; records the new local state. */
	public Outcome apply(Prepared prepared, ConfirmHandler confirm, ProgressListener progress) throws IOException {
		if (prepared.alreadyCurrent()) {
			return new Outcome(prepared, null, false, false);
		}
		if (confirm != null && !confirm.confirm(prepared)) {
			return new Outcome(prepared, null, false, true);
		}
		final ApplyResult applied = synchronizer.apply(prepared, progress).apply();
		return new Outcome(prepared, applied, true, false);
	}

	/** Deletes every cached working copy. Only called while no sync is running. */
	public static void clearCache(Path cacheRoot) throws IOException {
		if (!Files.isDirectory(cacheRoot)) {
			return;
		}
		try (var stream = Files.list(cacheRoot)) {
			for (Path p : stream.toList()) {
				deleteRecursively(p);
			}
		}
	}

	private static void deleteRecursively(Path path) throws IOException {
		if (Files.isDirectory(path)) {
			try (var stream = Files.list(path)) {
				for (Path p : stream.toList()) {
					deleteRecursively(p);
				}
			}
		}
		Files.deleteIfExists(path);
	}

	/** Heuristic for "is this really a game directory?" - used only to warn before the first pull. */
	public static boolean looksLikeGameDir(Path dir) {
		final List<String> markers = new ArrayList<>(List.of("mods", "versions", "saves", "options.txt", "logs",
				"launcher_profiles.json", "config", "resourcepacks", "shaderpacks", ".gitlink"));
		for (String marker : markers) {
			if (Files.exists(dir.resolve(marker))) {
				return true;
			}
		}
		return false;
	}

	/** Turns the exceptions of the sync engine into a message a player can act on. */
	public static String describe(Throwable t) {
		final StringBuilder chain = new StringBuilder();
		for (Throwable c = t; c != null; c = c.getCause()) {
			if (c.getMessage() != null) {
				chain.append(c.getMessage()).append(" | ");
			}
		}
		final String raw = chain.toString().toLowerCase(Locale.ROOT);

		if (raw.contains("git@") || raw.contains("ssh://")) {
			return "不支持 SSH 地址，请使用 https://github.com/<用户名>/<仓库>.git（私有仓库请填写访问令牌）。";
		}
		if (raw.contains("not authorized") || raw.contains("authentication") || raw.contains("401") || raw.contains("403")) {
			return "身份验证失败：私有仓库需要在「访问令牌」中填写具有该仓库读取权限的 GitHub Token。";
		}
		if (raw.contains("invalid remote") || raw.contains("not found: http") || raw.contains("404")) {
			return "无法访问该仓库：地址不存在，或令牌没有访问权限。请核对仓库地址。";
		}
		if (raw.contains("branch") && raw.contains("not found")) {
			return "仓库中没有这个分支：请核对分支名（默认 dist），并确认服务端已执行过 /gitlink publish。";
		}
		if (raw.contains("manifest not found")) {
			return "仓库里没有 manifest.json：服务端还没有执行过 /gitlink publish。";
		}
		if (raw.contains("unknownhost") || raw.contains("connect") || raw.contains("timed out") || raw.contains("network")
				|| raw.contains("ssl") || raw.contains("handshake") || raw.contains("broken pipe")) {
			return "无法连接到远端仓库，请检查网络后重试。";
		}
		final String message = t.getMessage() == null ? t.toString() : t.getMessage();
		if (t instanceof SyncException) {
			return message + "\n（如果服务端刚改过模组，请让服主重新执行 /gitlink publish。）";
		}
		return message;
	}

	private static String blankToNull(String s) {
		return s == null || s.isBlank() ? null : s.trim();
	}
}
