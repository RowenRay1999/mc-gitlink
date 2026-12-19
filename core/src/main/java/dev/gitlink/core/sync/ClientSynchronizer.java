package dev.gitlink.core.sync;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import dev.gitlink.core.git.GitTransport;
import dev.gitlink.core.git.GitTransportException;
import dev.gitlink.core.hashing.Hashing;
import dev.gitlink.core.manifest.ManifestEntry;
import dev.gitlink.core.manifest.ManifestCodec;
import dev.gitlink.core.manifest.SyncManifest;
import dev.gitlink.core.util.SafePaths;

/**
 * Client-side entry point: bring this game directory to the state announced by the server (or,
 * for the standalone GUI client, to whatever a configured repository currently ships).
 *
 * <pre>
 *  clone/fetch repo  →  verify manifest hash == hash announced by the server
 *  →  verify every file's SHA-256  →  diff against .gitlink/managed.json  →  apply (with backup)
 *  →  write new managed.json
 * </pre>
 * The Minecraft connection is the trust channel of the mod: the content hash arrives over the
 * server connection, so a tampered repository (or a stale CDN) is detected before anything is
 * copied. A caller that has no independent source of truth passes {@code contentHash == null};
 * the manifest must then at least agree with its own entries and files.
 *
 * <p>The work is split in two so that interactive clients can show the plan first:
 * {@link #prepare} never touches the game directory, {@link #apply} only copies what was planned.</p>
 */
public final class ClientSynchronizer {

	/**
	 * What to sync to.
	 *
	 * @param contentHash the hash announced by the server, or {@code null} when the caller has no
	 *                    independent source of truth (standalone GUI client: the repository itself
	 *                    is what the user configured)
	 */
	public record SyncTarget(String repoUrl, String branch, String contentHash, String readToken, boolean shallowFetch) {
	}

	/**
	 * @param alreadyCurrent {@code true} when no file had to change
	 * @param commitId       the git commit that was applied (for diagnostics)
	 */
	public record SyncResult(SyncPlan plan, ApplyResult apply, String contentHash, boolean alreadyCurrent, String commitId) {
	}

	/** Repository fetched and verified, plan computed, game directory still untouched. */
	public record Prepared(SyncManifest manifest, SyncPlan plan, Path repoDir, String commitId) {

		public boolean alreadyCurrent() {
			return plan.isEmpty();
		}
	}

	/** Receives coarse progress updates; implementations must be thread-safe. */
	@FunctionalInterface
	public interface ProgressListener {
		ProgressListener NOOP = (stage, percent) -> { };

		void update(String stage, int percent);
	}

	private static final String STAGE_CLONE = "clone";
	private static final String STAGE_FETCH = "fetch";
	private static final String STAGE_VERIFY = "verify";
	private static final String STAGE_APPLY = "apply";

	private final Path gameDir;
	private final Path repoRoot;
	private final int keepBackups;

	public ClientSynchronizer(Path gameDir, Path repoRoot, int keepBackups) {
		this.gameDir = gameDir;
		this.repoRoot = repoRoot;
		this.keepBackups = keepBackups;
	}

	/** One directory per remote URL so several servers can share a client without clobbering each other. */
	public Path repoDirFor(String repoUrl) {
		return repoRoot.resolve(Hashing.sha256(repoUrl).substring(0, 16));
	}

	/** Fetches (or clones) the repository, verifies it and computes the plan. Does not modify the game directory. */
	public Prepared prepare(SyncTarget target, ProgressListener progress)
			throws SyncException, GitTransportException, IOException {
		final Path repoDir = repoDirFor(target.repoUrl());

		try (GitTransport git = updateWorkingCopy(target, repoDir, progress)) {
			progress.update(STAGE_VERIFY, 0);
			final SyncManifest manifest = ManifestCodec.readOrThrow(repoDir.resolve(SyncManifest.FILE_NAME));

			if (target.contentHash() != null) {
				if (!target.contentHash().equals(manifest.contentHash())) {
					throw new SyncException("repository content does not match the server: server=" + target.contentHash()
							+ " repo=" + manifest.contentHash() + " (run /gitlink publish on the server)");
				}
			} else if (!manifest.contentHash().equals(SyncManifest.computeContentHash(manifest.shippedEntries().toList()))) {
				throw new SyncException("manifest content hash does not match its own entries - the repository is inconsistent"
						+ " (run /gitlink publish on the server)");
			}
			verifyFiles(manifest, repoDir, progress);

			final LocalState state = LocalState.load(gameDir);
			final SyncPlan plan = new SyncPlanner(gameDir, state).plan(manifest);
			return new Prepared(manifest, plan, repoDir, git.headId());
		}
	}

	/** Applies a {@link Prepared} plan (with backup of what it replaces) and records the new local state. */
	public SyncResult apply(Prepared prepared, ProgressListener progress) throws IOException {
		progress.update(STAGE_APPLY, 0);
		final ApplyResult applied = new FileApplier(gameDir, keepBackups).apply(prepared.plan(), prepared.repoDir());

		final Map<String, String> files = new LinkedHashMap<>();
		for (ManifestEntry e : prepared.manifest().shippedEntries().toList()) {
			files.put(e.file(), e.sha256());
		}
		new LocalState(prepared.manifest().contentHash(), Map.copyOf(files)).save(gameDir);
		progress.update(STAGE_APPLY, 100);

		return new SyncResult(prepared.plan(), applied, prepared.manifest().contentHash(),
				prepared.alreadyCurrent(), prepared.commitId());
	}

	/** prepare + apply in one go (the path used by the in-game client mod). */
	public SyncResult sync(SyncTarget target, ProgressListener progress)
			throws SyncException, GitTransportException, IOException {
		return apply(prepare(target, progress), progress);
	}

	private GitTransport updateWorkingCopy(SyncTarget target, Path repoDir, ProgressListener progress)
			throws GitTransportException, IOException {
		if (!GitTransport.isRepository(repoDir)) {
			progress.update(STAGE_CLONE, 0);
			Files.createDirectories(repoRoot);
			return GitTransport.cloneShallow(repoDir, target.repoUrl(), target.branch(), target.readToken());
		}
		progress.update(STAGE_FETCH, 0);
		final GitTransport git = GitTransport.open(repoDir, target.repoUrl(), target.branch(), target.readToken());
		git.fetchAndReset(target.shallowFetch());
		return git;
	}

	/** Re-hashes every shipped file in the working copy; fails before anything touches the game directory. */
	private static void verifyFiles(SyncManifest manifest, Path repoDir, ProgressListener progress)
			throws SyncException, IOException {
		final List<ManifestEntry> entries = manifest.shippedEntries().toList();
		for (int i = 0; i < entries.size(); i++) {
			final ManifestEntry entry = entries.get(i);
			final Path file = SafePaths.resolveUnder(repoDir, entry.file());
			if (!Files.isRegularFile(file)) {
				throw new SyncException("file listed in manifest is missing from repository: " + entry.file());
			}
			if (Files.size(file) != entry.size()) {
				throw new SyncException("size mismatch for " + entry.file() + ": manifest=" + entry.size() + " repo=" + Files.size(file));
			}
			if (!Hashing.sha256(file).equalsIgnoreCase(entry.sha256())) {
				throw new SyncException("checksum mismatch for " + entry.file());
			}
			progress.update(STAGE_VERIFY, (i + 1) * 100 / entries.size());
		}
	}
}
