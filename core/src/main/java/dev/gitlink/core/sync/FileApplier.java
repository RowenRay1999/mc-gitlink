package dev.gitlink.core.sync;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

import dev.gitlink.core.util.SafePaths;

/**
 * Applies a {@link SyncPlan} to the game directory.
 *
 * <p>Safety model: every existing file that is overwritten or removed is first copied to
 * {@code .gitlink/backup/<timestamp>/}. Files that cannot be deleted (Windows keeps loaded jars
 * locked) are renamed to {@code <name>.gitlink-old} instead, which Fabric ignores; they are
 * deleted on the next start by {@link #cleanupLeftovers(Path)}.</p>
 */
public final class FileApplier {

	public static final String BACKUP_DIR = "backup";
	private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

	private final Path gameDir;
	private final int keepBackups;

	public FileApplier(Path gameDir, int keepBackups) {
		this.gameDir = gameDir;
		this.keepBackups = Math.max(0, keepBackups);
	}

	public ApplyResult apply(SyncPlan plan, Path repoDir) throws IOException {
		int applied = 0;
		int removed = 0;
		final List<String> retired = new ArrayList<>();
		Path backupDir = null;

		for (SyncAction action : plan.actions()) {
			final Path target = SafePaths.resolveUnder(gameDir, action.file());
			if (Files.exists(target)) {
				if (backupDir == null) {
					backupDir = newBackupDir();
				}
				backup(target, backupDir);
			}
			switch (action.type()) {
				case ADD, UPDATE, REPLACE_UNMANAGED -> {
					if (Files.exists(target) && !deleteOrRetire(target)) {
						retired.add(action.file());
					}
					final Path source = repoDir.resolve(action.file());
					if (!Files.isRegularFile(source)) {
						throw new IOException("file missing from repository: " + action.file());
					}
					Files.createDirectories(target.getParent());
					final Path tmp = target.resolveSibling(target.getFileName() + ".gitlink-tmp");
					Files.copy(source, tmp, StandardCopyOption.REPLACE_EXISTING);
					try {
						Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
					} catch (java.nio.file.AtomicMoveNotSupportedException e) {
						Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
					}
					applied++;
				}
				case REMOVE -> {
					if (Files.exists(target) && !deleteOrRetire(target)) {
						retired.add(action.file());
					} else {
						removed++;
					}
				}
			}
		}
		pruneBackups();
		return new ApplyResult(applied, removed, List.copyOf(retired), backupDir);
	}

	private Path newBackupDir() throws IOException {
		final Path dir = gameDir.resolve(LocalState.STATE_DIR).resolve(BACKUP_DIR).resolve(LocalDateTime.now().format(STAMP));
		int i = 1;
		Path candidate = dir;
		while (Files.exists(candidate)) {
			candidate = dir.resolveSibling(dir.getFileName() + "-" + i++);
		}
		Files.createDirectories(candidate);
		return candidate;
	}

	private static void backup(Path target, Path backupDir) throws IOException {
		final String name = target.getFileName().toString();
		final Path dest = backupDir.resolve(name);
		Files.copy(target, dest, StandardCopyOption.REPLACE_EXISTING);
	}

	/** Deletes {@code target}; when that fails (locked jar) renames it to {@code *.gitlink-old}. */
	public static boolean deleteOrRetire(Path target) throws IOException {
		try {
			Files.deleteIfExists(target);
			return true;
		} catch (IOException locked) {
			retire(target);
			return false;
		}
	}

	public static void retire(Path target) throws IOException {
		Files.move(target, target.resolveSibling(target.getFileName() + SafePaths.RETIRED_SUFFIX), StandardCopyOption.REPLACE_EXISTING);
	}

	/** Deletes {@code *.gitlink-old} and {@code *.gitlink-tmp} leftovers inside managed roots. Call on start-up. */
	public static int cleanupLeftovers(Path gameDir) {
		int removed = 0;
		for (String root : SafePaths.MANAGED_ROOTS) {
			final Path dir = gameDir.resolve(root);
			if (!Files.isDirectory(dir)) {
				continue;
			}
			try (Stream<Path> walk = Files.walk(dir)) {
				for (Path p : walk.filter(p -> p.getFileName().toString().endsWith(SafePaths.RETIRED_SUFFIX)
						|| p.getFileName().toString().endsWith(".gitlink-tmp")).toList()) {
					if (deleteOrRetire(p)) {
						removed++;
					}
				}
			} catch (IOException ignored) {
				// best effort
			}
		}
		return removed;
	}

	/** Keeps only the newest {@code keepBackups} backup directories. */
	public void pruneBackups() throws IOException {
		if (keepBackups < 0) {
			return;
		}
		final Path root = gameDir.resolve(LocalState.STATE_DIR).resolve(BACKUP_DIR);
		if (!Files.isDirectory(root)) {
			return;
		}
		try (Stream<Path> list = Files.list(root)) {
			final List<Path> dirs = list.sorted(Comparator.comparing((Path p) -> p.getFileName().toString()).reversed()).toList();
			for (int i = keepBackups; i < dirs.size(); i++) {
				deleteRecursively(dirs.get(i));
			}
		}
	}

	private static void deleteRecursively(Path dir) throws IOException {
		try (Stream<Path> walk = Files.walk(dir)) {
			for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) {
				Files.deleteIfExists(p);
			}
		}
	}
}
