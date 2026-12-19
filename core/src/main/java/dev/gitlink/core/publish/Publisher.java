package dev.gitlink.core.publish;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import dev.gitlink.core.git.GitTransport;
import dev.gitlink.core.git.GitTransportException;
import dev.gitlink.core.manifest.ManifestCodec;
import dev.gitlink.core.manifest.ManifestEntry;
import dev.gitlink.core.manifest.SyncManifest;
import dev.gitlink.core.publish.ManifestBuilder.Built;
import dev.gitlink.core.publish.ManifestBuilder.PublishSettings;
import dev.gitlink.core.publish.ManifestBuilder.StagedFile;
import dev.gitlink.core.util.SafePaths;

/**
 * Server-side entry point: build the manifest, mirror the shipped files into the repository
 * working copy, commit and push.
 *
 * <p>Snapshot mode (default) amends the single commit and force-pushes, so the GitHub repository
 * never grows in history while clients only download the objects they do not have yet.</p>
 */
public final class Publisher {

	public enum HistoryMode {
		/** One commit per branch, rewritten on every publish (default). */
		SNAPSHOT,
		/** A new commit per publish, normal push. */
		APPEND
	}

	/**
	 * @param changed      whether the commit differs from the previous HEAD
	 * @param contentHash  the new manifest content hash
	 * @param commitId     the pushed commit
	 * @param warnings     from the manifest builder
	 */
	public record PublishResult(boolean changed, String contentHash, String commitId, List<String> warnings) {
	}

	private final Path gameDir;
	private final Path repoDir;
	private final PublishSettings settings;
	private final HistoryMode historyMode;

	public Publisher(Path gameDir, Path repoDir, PublishSettings settings, HistoryMode historyMode) {
		this.gameDir = gameDir;
		this.repoDir = repoDir;
		this.settings = settings;
		this.historyMode = historyMode;
	}

	/** Builds the manifest without touching the repository (used by {@code /gitlink check}). */
	public Built preview(String gitlinkVersion, String mcVersion, String loaderVersion) throws IOException {
		return new ManifestBuilder(gameDir, settings).build(gitlinkVersion, mcVersion, loaderVersion);
	}

	public PublishResult publish(String gitlinkVersion, String mcVersion, String loaderVersion,
			String repoUrl, String branch, String token) throws IOException, GitTransportException {
		final Built built = preview(gitlinkVersion, mcVersion, loaderVersion);

		try (GitTransport git = GitTransport.open(repoDir, repoUrl, branch, token)) {
			final SyncManifest previous = readPreviousManifest();
			final String previousHash = previous == null ? null : previous.contentHash();

			// 1. remove files that are no longer shipped (keep .git and manifest.json)
			final Set<String> wanted = new java.util.HashSet<>();
			for (StagedFile f : built.files()) {
				wanted.add(f.entry().file());
			}
			deleteStale(wanted);

			// 2. copy shipped files whose hash changed
			int copied = 0;
			for (StagedFile f : built.files()) {
				final Path dest = SafePaths.resolveUnder(repoDir, f.entry().file());
				if (Files.isRegularFile(dest) && previousHash != null && isUnchanged(f.entry(), previous)) {
					continue;
				}
				Files.createDirectories(dest.getParent());
				Files.copy(f.source(), dest, StandardCopyOption.REPLACE_EXISTING);
				copied++;
			}

			// 3. manifest
			ManifestCodec.write(built.manifest(), repoDir.resolve(SyncManifest.FILE_NAME));

			// 4. commit + push
			git.stageAll();
			final String message = "gitlink " + built.manifest().contentHash().substring(0, 12)
					+ " (" + built.manifest().generatedAt() + ")";
			final String commitId = git.commit(message, historyMode == HistoryMode.SNAPSHOT);
			final boolean changed = !built.manifest().contentHash().equals(previousHash);
			if (commitId != null) {
				git.push(historyMode == HistoryMode.SNAPSHOT);
			}
			return new PublishResult(changed, built.manifest().contentHash(), commitId, built.warnings());
		}
	}

	private static boolean isUnchanged(ManifestEntry entry, SyncManifest previous) {
		return previous.allEntries().anyMatch(p -> p.file().equals(entry.file()) && p.sha256().equalsIgnoreCase(entry.sha256()));
	}

	private SyncManifest readPreviousManifest() {
		try {
			return ManifestCodec.read(repoDir.resolve(SyncManifest.FILE_NAME));
		} catch (IOException | RuntimeException e) {
			return null;
		}
	}

	/** Deletes everything under the managed roots in the repo that is not shipped anymore, then prunes empty dirs. */
	private void deleteStale(Set<String> wanted) throws IOException {
		for (String root : SafePaths.MANAGED_ROOTS) {
			final Path dir = repoDir.resolve(root);
			if (!Files.isDirectory(dir)) {
				continue;
			}
			final List<Path> files;
			try (Stream<Path> walk = Files.walk(dir)) {
				files = walk.filter(Files::isRegularFile).toList();
			}
			for (Path p : files) {
				final String rel = root + "/" + SafePaths.toRepoString(dir.relativize(p));
				if (!wanted.contains(rel)) {
					Files.deleteIfExists(p);
				}
			}
			try (Stream<Path> walk = Files.walk(dir)) {
				for (Path d : walk.filter(Files::isDirectory).sorted(java.util.Comparator.reverseOrder()).toList()) {
					if (!d.equals(dir)) {
						try (Stream<Path> left = Files.list(d)) {
							if (left.findAny().isEmpty()) {
								Files.deleteIfExists(d);
							}
						}
					}
				}
			}
		}
	}

	/** Only files inside managed roots are ever removed from the repo; the manifest is overwritten separately. */
	public static List<String> listStale(Path repoDir, Set<String> wanted) throws IOException {
		final List<String> stale = new ArrayList<>();
		for (String root : SafePaths.MANAGED_ROOTS) {
			final Path dir = repoDir.resolve(root);
			if (!Files.isDirectory(dir)) {
				continue;
			}
			try (Stream<Path> walk = Files.walk(dir)) {
				walk.filter(Files::isRegularFile).forEach(p -> {
					final String rel = root + "/" + SafePaths.toRepoString(dir.relativize(p));
					if (!wanted.contains(rel)) {
						stale.add(rel);
					}
				});
			}
		}
		return stale;
	}
}
