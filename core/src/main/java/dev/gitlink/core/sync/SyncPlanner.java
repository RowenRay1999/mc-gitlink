package dev.gitlink.core.sync;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import dev.gitlink.core.hashing.Hashing;
import dev.gitlink.core.manifest.ManifestEntry;
import dev.gitlink.core.manifest.SyncManifest;
import dev.gitlink.core.modmeta.FabricModMetadata;
import dev.gitlink.core.modmeta.ModMetadataReader;
import dev.gitlink.core.util.SafePaths;

/**
 * Computes the {@link SyncPlan} that brings a client from its {@link LocalState} to a {@link SyncManifest}.
 *
 * <p>Rules:</p>
 * <ul>
 *   <li>shipped entry missing locally &rarr; ADD</li>
 *   <li>shipped entry present with a different SHA-256 &rarr; UPDATE (REPLACE_UNMANAGED when GitLink did not put it there)</li>
 *   <li>file in local state but no longer shipped &rarr; REMOVE</li>
 *   <li>an unmanaged jar in {@code mods/} providing the same mod id as a shipped mod &rarr; REMOVE (it would crash the client with a duplicate-mod error)</li>
 * </ul>
 * Only files listed in the local state, or jars proven to duplicate a shipped mod, are ever removed.
 */
public final class SyncPlanner {

	private final Path gameDir;
	private final LocalState state;

	public SyncPlanner(Path gameDir, LocalState state) {
		this.gameDir = gameDir;
		this.state = state;
	}

	public SyncPlan plan(SyncManifest manifest) throws IOException {
		final List<SyncAction> actions = new ArrayList<>();
		final Map<String, ManifestEntry> shipped = new HashMap<>();
		final Map<String, String> modIdsToShip = new HashMap<>();

		for (ManifestEntry entry : manifest.shippedEntries().toList()) {
			shipped.put(entry.file(), entry);
			if (entry.id() != null && !entry.id().isBlank() && entry.file().startsWith(TargetFolder.MODS.root() + "/")) {
				modIdsToShip.put(entry.id().toLowerCase(Locale.ROOT), entry.file());
			}
			final Path local = SafePaths.resolveUnder(gameDir, entry.file());
			if (!Files.isRegularFile(local)) {
				actions.add(new SyncAction(ActionType.ADD, entry.file(), entry, null));
				continue;
			}
			final String current = Hashing.sha256(local);
			if (!current.equalsIgnoreCase(entry.sha256())) {
				final boolean ours = state.files().containsKey(entry.file());
				actions.add(new SyncAction(ours ? ActionType.UPDATE : ActionType.REPLACE_UNMANAGED, entry.file(), entry, current));
			}
		}

		for (String file : state.files().keySet()) {
			if (shipped.containsKey(file)) {
				continue;
			}
			final Path local = SafePaths.resolveUnder(gameDir, file);
			if (Files.exists(local)) {
				actions.add(new SyncAction(ActionType.REMOVE, file, null, Hashing.sha256(local)));
			}
		}

		if (!modIdsToShip.isEmpty()) {
			actions.addAll(findDuplicateMods(modIdsToShip, shipped));
		}

		final boolean restart = actions.stream().anyMatch(SyncAction::requiresRestart);
		return new SyncPlan(List.copyOf(actions), restart);
	}

	/** Scans {@code mods/} for jars that are not shipped but provide a mod id that is shipped. */
	private List<SyncAction> findDuplicateMods(Map<String, String> modIdsToShip, Map<String, ManifestEntry> shipped) {
		final List<SyncAction> duplicates = new ArrayList<>();
		final Path modsDir = gameDir.resolve(TargetFolder.MODS.root());
		if (!Files.isDirectory(modsDir)) {
			return duplicates;
		}
		try (var stream = Files.list(modsDir)) {
			for (Path jar : stream.filter(SyncPlanner::isJar).toList()) {
				final String key = TargetFolder.MODS.root() + "/" + SafePaths.toRepoString(modsDir.relativize(jar));
				if (shipped.containsKey(key)) {
					continue;
				}
				final Optional<FabricModMetadata> meta = ModMetadataReader.read(jar);
				if (meta.isPresent() && modIdsToShip.containsKey(meta.get().id().toLowerCase(Locale.ROOT))) {
					duplicates.add(new SyncAction(ActionType.REMOVE, key, null, Hashing.sha256(jar)));
				}
			}
		} catch (IOException e) {
			// unreadable jar: treat as not a duplicate, never block joining on it
		}
		return duplicates;
	}

	private static boolean isJar(Path p) {
		return Files.isRegularFile(p) && p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jar");
	}
}
