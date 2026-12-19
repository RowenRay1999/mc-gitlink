package dev.gitlink.core.publish;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.nio.file.FileSystems;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import dev.gitlink.core.hashing.Hashing;
import dev.gitlink.core.manifest.EntrySide;
import dev.gitlink.core.manifest.ManifestEntry;
import dev.gitlink.core.manifest.SyncManifest;
import dev.gitlink.core.modmeta.FabricModMetadata;
import dev.gitlink.core.modmeta.ModClassifier;
import dev.gitlink.core.modmeta.ModMetadataReader;
import dev.gitlink.core.util.SafePaths;

/**
 * Scans the server's game directory and decides what to publish.
 *
 * <p>Nothing is copied here; the result is a list of (source file, manifest entry) pairs that
 * {@link Publisher} then stages into the repository working copy.</p>
 */
public final class ManifestBuilder {

	/** Which parts of the game directory are published, plus ignore lists and classifier overrides. */
	public record PublishSettings(
			boolean syncConfigs,
			List<String> configIgnores,
			boolean syncResourcepacks,
			boolean syncShaderpacks,
			List<String> modIgnores,
			Set<String> forceClient,
			Set<String> forceServerOnly) {

		public static PublishSettings defaults() {
			return new PublishSettings(true,
					List.of("**/*.local.*", "**/server.properties", "**/*.token", "**/*.secret"),
					true, true, List.of(), Set.of(), Set.of());
		}
	}

	/** One file to publish. */
	public record StagedFile(Path source, ManifestEntry entry) {
	}

	/**
	 * @param manifest     the manifest
	 * @param files        the files referenced by the manifest, in the same order as {@code manifest.allEntries()}
	 * @param warnings     human-readable notes about skipped or ambiguous files
	 */
	public record Built(SyncManifest manifest, List<StagedFile> files, List<String> warnings) {
	}

	/** Server-side only: config files that never leave the server (repo-relative glob patterns). */
	private static final List<String> CONFIG_EXCLUDES = List.of("config/gitlink.json", "config/gitlink/**", "config/gitlink-client.json");
	private static final Set<String> PACK_EXTENSIONS = Set.of(".zip", ".jar", ".mcpack");

	private final Path gameDir;
	private final PublishSettings settings;
	private final ModClassifier classifier;

	public ManifestBuilder(Path gameDir, PublishSettings settings) {
		this.gameDir = gameDir;
		this.settings = settings;
		this.classifier = new ModClassifier(settings.forceClient(), settings.forceServerOnly());
	}

	public Built build(String gitlinkVersion, String mcVersion, String loaderVersion) throws IOException {
		final List<String> warnings = new ArrayList<>();
		final List<StagedFile> files = new ArrayList<>();

		final List<ManifestEntry> mods = collectMods(files, warnings);
		final List<ManifestEntry> resourcepacks = settings.syncResourcepacks() ? collectPacks("resourcepacks", files, warnings) : List.of();
		final List<ManifestEntry> shaderpacks = settings.syncShaderpacks() ? collectPacks("shaderpacks", files, warnings) : List.of();
		final List<ManifestEntry> configs = settings.syncConfigs() ? collectConfigs(files, warnings) : List.of();

		final SyncManifest raw = new SyncManifest(SyncManifest.SCHEMA_VERSION, gitlinkVersion, mcVersion, loaderVersion,
				OffsetDateTime.now().toString(), "", mods, resourcepacks, shaderpacks, configs);
		final SyncManifest manifest = raw.withContentHash();
		return new Built(manifest, List.copyOf(files), List.copyOf(warnings));
	}

	private List<ManifestEntry> collectMods(List<StagedFile> out, List<String> warnings) throws IOException {
		final Path dir = gameDir.resolve("mods");
		final List<ManifestEntry> entries = new ArrayList<>();
		if (!Files.isDirectory(dir)) {
			return entries;
		}
		final Map<String, String> seenIds = new LinkedHashMap<>();
		try (Stream<Path> list = Files.list(dir)) {
			for (Path jar : list.filter(Files::isRegularFile).filter(p -> isJar(p)).sorted().toList()) {
				final String rel = "mods/" + jar.getFileName();
				if (matchesAny(rel, settings.modIgnores())) {
					warnings.add("ignored by modIgnores: " + rel);
					continue;
				}
				final FabricModMetadata meta = ModMetadataReader.read(jar).orElse(null);
				if (meta == null) {
					warnings.add("not a Fabric mod, skipped: " + rel);
					continue;
				}
				final String idKey = meta.id().toLowerCase(Locale.ROOT);
				if (seenIds.containsKey(idKey)) {
					warnings.add("duplicate mod id " + meta.id() + ": " + seenIds.get(idKey) + " and " + rel);
				} else {
					seenIds.put(idKey, rel);
				}
				final EntrySide side = classifier.classify(meta);
				final ManifestEntry entry = new ManifestEntry(meta.id(), meta.name(), meta.version(), rel,
						Hashing.sha256(jar), Files.size(jar), meta.environment(), side);
				entries.add(entry);
				// server-only mods are listed in the manifest for diagnostics but not staged
				if (entry.isShipped()) {
					out.add(new StagedFile(jar, entry));
				}
			}
		}
		return entries;
	}

	private List<ManifestEntry> collectPacks(String root, List<StagedFile> out, List<String> warnings) throws IOException {
		final Path dir = gameDir.resolve(root);
		final List<ManifestEntry> entries = new ArrayList<>();
		if (!Files.isDirectory(dir)) {
			return entries;
		}
		try (Stream<Path> walk = Files.walk(dir)) {
			for (Path p : walk.filter(Files::isRegularFile).filter(ManifestBuilder::isPack).sorted().toList()) {
				final String rel = root + "/" + SafePaths.toRepoString(dir.relativize(p));
				final ManifestEntry entry = new ManifestEntry(null, null, null, rel, Hashing.sha256(p), Files.size(p), "*", EntrySide.CLIENT);
				entries.add(entry);
				out.add(new StagedFile(p, entry));
			}
		}
		return entries;
	}

	private List<ManifestEntry> collectConfigs(List<StagedFile> out, List<String> warnings) throws IOException {
		final Path dir = gameDir.resolve("config");
		final List<ManifestEntry> entries = new ArrayList<>();
		if (!Files.isDirectory(dir)) {
			return entries;
		}
		final List<String> ignores = new ArrayList<>(settings.configIgnores());
		ignores.addAll(CONFIG_EXCLUDES);
		try (Stream<Path> walk = Files.walk(dir)) {
			for (Path p : walk.filter(Files::isRegularFile).sorted().toList()) {
				final String rel = "config/" + SafePaths.toRepoString(dir.relativize(p));
				if (matchesAny(rel, ignores)) {
					continue;
				}
				final ManifestEntry entry = ManifestEntry.file(rel, Hashing.sha256(p), Files.size(p));
				entries.add(entry);
				out.add(new StagedFile(p, entry));
			}
		}
		return entries;
	}

	private static boolean isJar(Path p) {
		return p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jar");
	}

	private static boolean isPack(Path p) {
		final String name = p.getFileName().toString().toLowerCase(Locale.ROOT);
		return PACK_EXTENSIONS.stream().anyMatch(name::endsWith);
	}

	/** Glob matching with {@code *} and {@code **}; patterns are matched against the repo-relative path. */
	static boolean matchesAny(String relative, List<String> patterns) {
		for (String pattern : patterns) {
			if (pattern.isBlank()) {
				continue;
			}
			final PathMatcher matcher = FileSystems.getDefault().getPathMatcher("glob:" + pattern);
			if (matcher.matches(Path.of(relative)) || relative.equals(pattern) || Path.of(relative).getFileName().toString().equals(pattern)) {
				return true;
			}
		}
		return false;
	}
}
