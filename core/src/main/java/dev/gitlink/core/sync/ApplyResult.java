package dev.gitlink.core.sync;

import java.util.List;

/**
 * @param applied      number of files copied from the repository
 * @param removed      number of files removed (incl. unmanaged duplicates)
 * @param retired      files that could not be deleted (Windows lock) and were renamed to {@code *.gitlink-old}
 * @param backupDir    directory the previous versions were copied to, or {@code null}
 */
public record ApplyResult(int applied, int removed, List<String> retired, java.nio.file.Path backupDir) {

	public boolean anythingChanged() {
		return applied + removed > 0;
	}
}
