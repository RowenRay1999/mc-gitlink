package dev.gitlink.core.manifest;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

import dev.gitlink.core.hashing.Hashing;

/**
 * The single source of truth stored at the repository root ({@code manifest.json}).
 *
 * <p>{@code contentHash} covers only the entries that are shipped to clients. Changing a
 * server-only mod therefore does not force clients to re-sync.</p>
 */
public record SyncManifest(
		int schemaVersion,
		String gitlinkVersion,
		String mcVersion,
		String loaderVersion,
		String generatedAt,
		String contentHash,
		List<ManifestEntry> mods,
		List<ManifestEntry> resourcepacks,
		List<ManifestEntry> shaderpacks,
		List<ManifestEntry> configs) {

	public static final int SCHEMA_VERSION = 1;
	public static final String FILE_NAME = "manifest.json";

	public SyncManifest {
		mods = List.copyOf(mods == null ? List.of() : mods);
		resourcepacks = List.copyOf(resourcepacks == null ? List.of() : resourcepacks);
		shaderpacks = List.copyOf(shaderpacks == null ? List.of() : shaderpacks);
		configs = List.copyOf(configs == null ? List.of() : configs);
	}

	/** Every entry, including server-only mods (kept for diagnostics only). */
	public Stream<ManifestEntry> allEntries() {
		return Stream.of(mods, resourcepacks, shaderpacks, configs).flatMap(List::stream);
	}

	/** Entries clients must have on disk. */
	public Stream<ManifestEntry> shippedEntries() {
		return allEntries().filter(ManifestEntry::isShipped);
	}

	/** Returns a copy with {@code contentHash} recomputed from the shipped entries. */
	public SyncManifest withContentHash() {
		return new SyncManifest(schemaVersion, gitlinkVersion, mcVersion, loaderVersion, generatedAt,
				computeContentHash(shippedEntries().toList()), mods, resourcepacks, shaderpacks, configs);
	}

	/**
	 * SHA-256 over the shipped entries sorted by file path: {@code file + '\0' + sha256 + '\n'}.
	 * Stable across machines because it only depends on the content and the {@code /}-separated path.
	 */
	public static String computeContentHash(Collection<ManifestEntry> entries) {
		final List<ManifestEntry> sorted = new ArrayList<>();
		for (ManifestEntry entry : entries) {
			if (entry.isShipped()) {
				sorted.add(entry);
			}
		}
		sorted.sort(Comparator.comparing(ManifestEntry::file));
		final StringBuilder sb = new StringBuilder();
		for (ManifestEntry entry : sorted) {
			sb.append(entry.file()).append('\0').append(entry.sha256()).append('\n');
		}
		return Hashing.sha256(sb.toString());
	}

	public static SyncManifest empty(String gitlinkVersion, String mcVersion, String loaderVersion) {
		return new SyncManifest(SCHEMA_VERSION, gitlinkVersion, mcVersion, loaderVersion,
				OffsetDateTime.now().toString(), "", List.of(), List.of(), List.of(), List.of());
	}
}
