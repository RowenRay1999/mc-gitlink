package dev.gitlink.core.sync;

import java.util.List;
import java.util.Set;

/** The complete diff between a server manifest and the local state of a client. */
public record SyncPlan(List<SyncAction> actions, boolean requiresRestart) {

	public static final SyncPlan EMPTY = new SyncPlan(List.of(), false);

	public boolean isEmpty() {
		return actions.isEmpty();
	}

	public long bytesToDownload() {
		return actions.stream()
				.filter(SyncAction::isShippedChange)
				.mapToLong(a -> a.entry() == null ? 0 : a.entry().size())
				.sum();
	}

	public Set<String> touchedFolders() {
		return actions.stream().map(a -> a.file().substring(0, a.file().indexOf('/'))).collect(java.util.stream.Collectors.toUnmodifiableSet());
	}

	public long count(ActionType type) {
		return actions.stream().filter(a -> a.type() == type).count();
	}
}
