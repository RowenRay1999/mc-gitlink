package dev.gitlink.core.modmeta;

import java.util.Map;
import java.util.Set;

/**
 * The subset of {@code fabric.mod.json} GitLink cares about.
 *
 * @param environment  {@code "client"}, {@code "server"} or {@code "*"}
 * @param entrypoints  entrypoint keys declared by the mod ({@code main}, {@code client}, ...)
 * @param depends      mod id to version predicate for {@code depends}
 */
public record FabricModMetadata(
		String id,
		String name,
		String version,
		String environment,
		Set<String> entrypoints,
		Map<String, String> depends) {

	public boolean isClientOnly() {
		return "client".equalsIgnoreCase(environment);
	}

	public boolean isServerOnly() {
		return "server".equalsIgnoreCase(environment);
	}
}
