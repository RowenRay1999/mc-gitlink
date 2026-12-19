package dev.gitlink.core.git;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.eclipse.jgit.api.CreateBranchCommand;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.ResetCommand;
import org.eclipse.jgit.api.errors.EmptyCommitException;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.Ref;
import org.eclipse.jgit.lib.StoredConfig;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.transport.CredentialsProvider;
import org.eclipse.jgit.transport.PushResult;
import org.eclipse.jgit.transport.RemoteRefUpdate;
import org.eclipse.jgit.transport.RefSpec;
import org.eclipse.jgit.transport.UsernamePasswordCredentialsProvider;

/**
 * Thin wrapper around JGit providing exactly what GitLink needs on both sides:
 * <ul>
 *   <li>server: open-or-init a working copy, stage everything, (snapshot-)commit, push</li>
 *   <li>client: shallow clone or fetch + hard reset to the remote branch</li>
 * </ul>
 *
 * <p>No system {@code git} binary is involved, which is what makes GitLink behave the same on
 * Ubuntu 20.04 / 22.04 / 24.04 and inside minimal Docker images.</p>
 */
public final class GitTransport implements AutoCloseable {

	private static final String REMOTE = "origin";
	private static final String USER_NAME = "GitLink";
	private static final String USER_EMAIL = "gitlink@localhost";

	private final Git git;
	private final String remoteUrl;
	private final String branch;
	private final CredentialsProvider credentials;

	private GitTransport(Git git, String remoteUrl, String branch, CredentialsProvider credentials) {
		this.git = git;
		this.remoteUrl = remoteUrl;
		this.branch = branch;
		this.credentials = credentials;
	}

	public String remoteUrl() {
		return remoteUrl;
	}

	public String branch() {
		return branch;
	}

	public Path directory() {
		return git.getRepository().getWorkTree().toPath();
	}

	public static boolean isRepository(Path dir) {
		return Files.isDirectory(dir.resolve(".git"));
	}

	/**
	 * Wraps a token for HTTPS. GitHub wants the PAT as the password (the username is ignored; the
	 * conventional value is {@code x-access-token}). With an empty password JGit does not even send
	 * the credentials, which shows up as "Authentication is required but no CredentialsProvider".
	 */
	public static CredentialsProvider credentials(String token) {
		if (token == null || token.isBlank()) {
			return null;
		}
		return new UsernamePasswordCredentialsProvider("x-access-token", token);
	}

	/** Opens an existing working copy or initialises an empty one configured for {@code remoteUrl}/{@code branch}. */
	public static GitTransport open(Path dir, String remoteUrl, String branch, String token) throws GitTransportException {
		try {
			Files.createDirectories(dir);
			final Git git = isRepository(dir)
					? Git.open(dir.toFile())
					: Git.init().setDirectory(dir.toFile()).setInitialBranch(branch).call();
			final StoredConfig config = git.getRepository().getConfig();
			config.setString("remote", REMOTE, "url", remoteUrl);
			config.setString("remote", REMOTE, "fetch", "+refs/heads/*:refs/remotes/" + REMOTE + "/*");
			config.setString("user", null, "name", USER_NAME);
			config.setString("user", null, "email", USER_EMAIL);
			config.setBoolean("core", null, "autocrlf", false);
			config.save();
			return new GitTransport(git, remoteUrl, branch, credentials(token));
		} catch (IOException | GitAPIException e) {
			throw new GitTransportException("cannot open repository at " + dir + ": " + GitTransportException.sanitize(e.getMessage()), e);
		}
	}

	/** Shallow clone of a single branch; the smallest possible first download for a client. */
	public static GitTransport cloneShallow(Path dir, String remoteUrl, String branch, String token) throws GitTransportException {
		try {
			Files.createDirectories(dir.getParent());
			final Git git = Git.cloneRepository()
					.setURI(remoteUrl)
					.setDirectory(dir.toFile())
					.setBranchesToClone(List.of(Constants.R_HEADS + branch))
					.setBranch(Constants.R_HEADS + branch)
					.setDepth(1)
					.setCredentialsProvider(credentials(token))
					.call();
			return new GitTransport(git, remoteUrl, branch, credentials(token));
		} catch (IOException | GitAPIException | RuntimeException e) {
			throw new GitTransportException("cannot clone " + remoteUrl + ": " + GitTransportException.sanitize(e.getMessage()), e);
		}
	}

	/** Creates the local branch tracking the remote one if it does not exist yet. */
	private void ensureLocalBranch() throws GitAPIException, IOException {
		final Ref remote = git.getRepository().exactRef(Constants.R_REMOTES + REMOTE + "/" + branch);
		if (remote == null) {
			return;
		}
		if (git.getRepository().exactRef(Constants.R_HEADS + branch) == null) {
			git.branchCreate()
					.setName(branch)
					.setStartPoint(remote.getName())
					.setUpstreamMode(CreateBranchCommand.SetupUpstreamMode.TRACK)
					.call();
		}
	}

	/**
	 * Fetches the remote branch and makes the working copy mirror it exactly
	 * ({@code fetch && git clean -fd && git reset --hard origin/<branch>}).
	 */
	public void fetchAndReset(boolean shallow) throws GitTransportException {
		try {
			final String remoteRef = Constants.R_REMOTES + REMOTE + "/" + branch;
			final var fetch = git.fetch()
					.setRemote(REMOTE)
					.setRefSpecs(new RefSpec("+" + Constants.R_HEADS + branch + ":" + remoteRef))
					.setCredentialsProvider(credentials);
			if (shallow) {
				fetch.setDepth(1);
			}
			fetch.call();

			ensureLocalBranch();
			git.clean().setCleanDirectories(true).setForce(true).call();
			git.reset().setMode(ResetCommand.ResetType.HARD).setRef(remoteRef).call();
		} catch (GitAPIException | IOException e) {
			throw new GitTransportException("cannot fetch " + remoteUrl + " (" + branch + "): " + GitTransportException.sanitize(e.getMessage()), e);
		}
	}

	public boolean hasHead() throws GitTransportException {
		return headId() != null;
	}

	public String headId() throws GitTransportException {
		try {
			final ObjectId id = git.getRepository().resolve(Constants.HEAD);
			return id == null ? null : id.getName();
		} catch (IOException e) {
			throw new GitTransportException("cannot read HEAD: " + e.getMessage(), e);
		}
	}

	/** Stages adds, modifications and deletions of the whole working copy. */
	public void stageAll() throws GitTransportException {
		try {
			git.add().addFilepattern(".").call();
			git.add().setUpdate(true).addFilepattern(".").call();
		} catch (GitAPIException e) {
			throw new GitTransportException("cannot stage files: " + e.getMessage(), e);
		}
	}

	/**
	 * Commits everything staged. With {@code amend} the previous commit is rewritten so the branch
	 * keeps a single commit (snapshot mode, pushed with force); the repository never accumulates
	 * history while clients still receive only the objects they are missing.
	 *
	 * @return the commit id, or {@code null} when there was nothing to commit
	 */
	public String commit(String message, boolean amend) throws GitTransportException {
		try {
			if (git.status().call().isClean()) {
				return null; // nothing staged or modified
			}
			final boolean amendable = amend && hasHead();
			final var rev = git.commit()
					.setMessage(message)
					.setAmend(amendable)
					.setSign(false)
					.setNoVerify(true)
					.call();
			return rev == null ? null : rev.getId().getName();
		} catch (EmptyCommitException e) {
			return null;
		} catch (GitAPIException e) {
			throw new GitTransportException("cannot commit: " + e.getMessage(), e);
		}
	}

	/** Pushes {@code branch} to the remote (force = snapshot mode). Returns the remote status for diagnostics. */
	public String push(boolean force) throws GitTransportException {
		try {
			final RefSpec spec = new RefSpec((force ? "+" : "") + Constants.R_HEADS + branch + ":" + Constants.R_HEADS + branch);
			final Iterable<PushResult> results = git.push()
					.setRemote(REMOTE)
					.setRefSpecs(spec)
					.setForce(force)
					.setCredentialsProvider(credentials)
					.call();
			final StringBuilder sb = new StringBuilder();
			for (PushResult result : results) {
				final RemoteRefUpdate update = result.getRemoteUpdate(Constants.R_HEADS + branch);
				if (update == null) {
					sb.append(result.getMessages()).append(' ');
					continue;
				}
				final RemoteRefUpdate.Status status = update.getStatus();
				sb.append(status).append(' ').append(update.getMessage() == null ? "" : update.getMessage()).append(' ');
				if (status != RemoteRefUpdate.Status.OK && status != RemoteRefUpdate.Status.UP_TO_DATE) {
					throw new GitTransportException("push failed: " + status + " " + update.getMessage());
				}
			}
			return sb.toString().trim();
		} catch (GitAPIException e) {
			throw new GitTransportException("cannot push to " + remoteUrl + ": " + GitTransportException.sanitize(e.getMessage()), e);
		}
	}

	/** Whether the working copy has uncommitted changes. */
	public boolean isClean() throws GitTransportException {
		try {
			return git.status().call().isClean();
		} catch (GitAPIException e) {
			throw new GitTransportException("cannot read status: " + e.getMessage(), e);
		}
	}

	/** Newest-first commit history of the current branch, at most {@code max} entries. */
	public List<RevCommit> log(int max) throws GitTransportException {
		try {
			final List<RevCommit> out = new ArrayList<>();
			final var it = git.log().setMaxCount(max).call().iterator();
			while (it.hasNext()) {
				out.add(it.next());
			}
			return out;
		} catch (GitAPIException e) {
			throw new GitTransportException("cannot read log: " + e.getMessage(), e);
		}
	}

	@Override
	public void close() {
		git.close();
	}
}
