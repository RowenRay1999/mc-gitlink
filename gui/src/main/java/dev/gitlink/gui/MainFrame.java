package dev.gitlink.gui;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.GridLayout;
import java.awt.Insets;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import javax.imageio.ImageIO;
import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComponent;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPasswordField;
import javax.swing.JProgressBar;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.border.EmptyBorder;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.DefaultTableModel;
import javax.swing.Timer;

import dev.gitlink.core.sync.ActionType;
import dev.gitlink.core.sync.ApplyResult;
import dev.gitlink.core.sync.ClientSynchronizer.Prepared;
import dev.gitlink.core.sync.LocalState;
import dev.gitlink.core.sync.SyncAction;
import dev.gitlink.core.util.GitLinkLog;
import dev.gitlink.core.manifest.SyncManifest;

/** The single window of the GUI client. All UI work happens on the EDT; sync runs on one worker thread. */
final class MainFrame extends JFrame {

	/** Values read from the form on the EDT right before a background operation starts. */
	private record Inputs(String repoUrl, String branch, String token, String expectedHash, Path instance, Path cache) {
	}

	private final GuiConfig config;
	private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
		final Thread t = new Thread(r, "GitLink-GUI-Worker");
		t.setDaemon(true);
		return t;
	});

	private final JTextField repoUrl = new JTextField(34);
	private final JTextField branch = new JTextField(8);
	private final JPasswordField token = new JPasswordField(34);
	private final JCheckBox rememberToken = new JCheckBox("记住令牌");
	private final JTextField instanceDir = new JTextField(34);
	private final JTextField cacheDir = new JTextField(34);
	private final JButton saveButton = new JButton("保存配置");
	private final JButton checkButton = new JButton("检查更新");
	private final JButton pullButton = new JButton("拉取并导入");
	private final JButton openButton = new JButton("打开实例目录");
	private final JButton clearCacheButton = new JButton("清空缓存");
	private final JProgressBar progress = new JProgressBar(0, 100);
	private final JLabel statusLabel = new JLabel("就绪");
	private final JLabel stateLabel = new JLabel(" ");
	private final JLabel manifestLabel = new JLabel("尚无远端信息：点击「检查更新」或「拉取并导入」从仓库获取。");
	private final DefaultTableModel planModel = new DefaultTableModel(new String[] { "操作", "文件", "大小" }, 0) {
		@Override
		public boolean isCellEditable(int row, int column) {
			return false;
		}
	};
	private final JTable planTable = new JTable(planModel);
	private final JTextArea logArea = new JTextArea();
	private final AtomicBoolean busy = new AtomicBoolean(false);
	/** The inputs captured on the EDT for the operation that is about to run. */
	private final AtomicReference<Inputs> currentInputs = new AtomicReference<>();

	MainFrame(GuiConfig config, Exception configError) {
		super("GitLink 客户端 " + GitLinkGui.version());
		this.config = config;
		setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
		addWindowListener(new WindowAdapter() {
			@Override
			public void windowClosing(WindowEvent e) {
				requestClose();
			}
		});
		build();
		loadFields();
		log("GitLink 客户端 %s · Java %s · %s", GitLinkGui.version(), System.getProperty("java.version"), Platform.describeOs());
		log("配置文件：%s", GuiConfig.file());
		if (configError != null) {
			log(GitLinkLog.Level.WARN, "无法读取配置文件，已使用默认值：%s", configError.getMessage());
		}
		refreshStateLabel();
		setPreferredSize(new Dimension(1000, 860));
		pack();
		setLocationRelativeTo(null);
	}

	// --- UI construction ---------------------------------------------------------------

	private void build() {
		final JPanel root = new JPanel(new BorderLayout(12, 12));
		root.setBorder(new EmptyBorder(12, 12, 12, 12));
		setContentPane(root);

		final JPanel remote = section("远端仓库（服务端执行 /gitlink publish 推送到的 GitHub 仓库）");
		row(remote, 0, "仓库地址", repoUrl, labeled("分支", branch));
		row(remote, 1, "访问令牌", token, rememberToken);
		hint(remote, 2, "公开仓库可留空；私有仓库需填写对该仓库有读取权限的 GitHub Token（建议只给只读权限）。不支持 SSH 地址。");

		final JPanel local = section("本地游戏实例");
		row(local, 0, "实例目录", instanceDir, browse(instanceDir, "选择 Minecraft 实例目录（含 mods、config 等的 .minecraft 或版本隔离目录）"));
		row(local, 1, "缓存目录", cacheDir, browse(cacheDir, "选择缓存目录（保存从仓库下载的文件，可被多个实例复用）"));
		hint(local, 2, "只会写入实例内的 mods/、config/、resourcepacks/、shaderpacks/，被替换或移除的文件先备份到 实例/.gitlink/backup/。");

		final JPanel top = new JPanel(new GridLayout(0, 1, 0, 10));
		top.add(remote);
		top.add(local);
		root.add(top, BorderLayout.NORTH);

		stateLabel.setFont(stateLabel.getFont().deriveFont(Font.BOLD));
		manifestLabel.setForeground(new Color(0x44, 0x44, 0x44));
		final JPanel stateLine = new JPanel();
		stateLine.setLayout(new BoxLayout(stateLine, BoxLayout.Y_AXIS));
		stateLine.setBorder(new EmptyBorder(2, 2, 6, 2));
		stateLine.add(stateLabel);
		stateLine.add(manifestLabel);

		planTable.setAutoCreateRowSorter(true);
		planTable.getColumnModel().getColumn(0).setPreferredWidth(170);
		planTable.getColumnModel().getColumn(1).setPreferredWidth(520);
		planTable.getColumnModel().getColumn(2).setPreferredWidth(90);
		planTable.getColumnModel().getColumn(0).setCellRenderer(new DefaultTableCellRenderer() {
			@Override
			public Component getTableCellRendererComponent(JTable table, Object value, boolean isSelected, boolean hasFocus,
					int row, int column) {
				final Component c = super.getTableCellRendererComponent(table, value, isSelected, hasFocus, row, column);
				if (!isSelected && value != null) {
					final String v = value.toString();
					setForeground(v.startsWith("移除") ? new Color(0xb0, 0x1c, 0x1c) : v.startsWith("替换") ? new Color(0xb2, 0x6a, 0x00) : table.getForeground());
				}
				return c;
			}
		});
		planTable.getColumnModel().getColumn(2).setCellRenderer(new DefaultTableCellRenderer() {
			@Override
			public Component getTableCellRendererComponent(JTable table, Object value, boolean isSelected, boolean hasFocus,
					int row, int column) {
				setHorizontalAlignment(SwingConstants.RIGHT);
				return super.getTableCellRendererComponent(table, value, isSelected, hasFocus, row, column);
			}
		});
		final JScrollPane tableScroll = new JScrollPane(planTable);
		tableScroll.setBorder(BorderFactory.createTitledBorder("本次变更（先预览，后导入）"));

		logArea.setEditable(false);
		logArea.setFont(new Font(Font.MONOSPACED, Font.PLAIN, Math.max(12, logArea.getFont().getSize())));
		logArea.setLineWrap(false);
		final JScrollPane logScroll = new JScrollPane(logArea);
		logScroll.setBorder(BorderFactory.createTitledBorder("日志"));

		final JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, tableScroll, logScroll);
		split.setResizeWeight(0.55);
		split.setDividerSize(8);
		split.setBorder(null);

		final JPanel middle = new JPanel(new BorderLayout(0, 4));
		middle.add(stateLine, BorderLayout.NORTH);
		middle.add(split, BorderLayout.CENTER);
		root.add(middle, BorderLayout.CENTER);

		pullButton.setFont(pullButton.getFont().deriveFont(Font.BOLD));
		pullButton.setToolTipText("从仓库拉取最新内容并导入到实例");
		checkButton.setToolTipText("只查看仓库里有什么变化，不改动实例");
		final JPanel buttons = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
		buttons.add(pullButton);
		buttons.add(checkButton);
		buttons.add(saveButton);
		buttons.add(openButton);
		buttons.add(clearCacheButton);

		progress.setPreferredSize(new Dimension(240, 18));
		progress.setStringPainted(true);
		final JPanel progressPanel = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
		progressPanel.add(statusLabel);
		progressPanel.add(progress);

		final JPanel bottom = new JPanel(new BorderLayout(12, 0));
		bottom.add(buttons, BorderLayout.WEST);
		bottom.add(progressPanel, BorderLayout.EAST);
		root.add(bottom, BorderLayout.SOUTH);

		getRootPane().setDefaultButton(pullButton);
		pullButton.addActionListener(e -> pull());
		checkButton.addActionListener(e -> checkUpdate());
		saveButton.addActionListener(e -> storeFields(true));
		openButton.addActionListener(e -> openInstance());
		clearCacheButton.addActionListener(e -> clearCache());
	}

	private static JPanel section(String title) {
		final JPanel p = new JPanel(new GridBagLayout());
		p.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createTitledBorder(title), new EmptyBorder(2, 8, 6, 8)));
		return p;
	}

	private static JComponent labeled(String text, JComponent c) {
		final JPanel p = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
		p.add(new JLabel(text));
		p.add(c);
		return p;
	}

	private static void row(JPanel p, int row, String label, JComponent field, JComponent... trailing) {
		final GridBagConstraints gbc = new GridBagConstraints();
		gbc.gridy = row;
		gbc.anchor = GridBagConstraints.BASELINE_LEADING;
		gbc.insets = new Insets(4, 0, 4, 8);
		gbc.gridx = 0;
		p.add(new JLabel(label), gbc);
		gbc.gridx = 1;
		gbc.weightx = 1;
		gbc.fill = GridBagConstraints.HORIZONTAL;
		gbc.insets = new Insets(4, 0, 4, 0);
		p.add(field, gbc);
		gbc.weightx = 0;
		gbc.fill = GridBagConstraints.NONE;
		gbc.insets = new Insets(4, 8, 4, 0);
		for (JComponent t : trailing) {
			gbc.gridx++;
			p.add(t, gbc);
		}
	}

	private static void hint(JPanel p, int row, String text) {
		final GridBagConstraints gbc = new GridBagConstraints();
		gbc.gridx = 1;
		gbc.gridy = row;
		gbc.gridwidth = 3;
		gbc.anchor = GridBagConstraints.LINE_START;
		gbc.insets = new Insets(0, 0, 2, 0);
		final JLabel l = new JLabel(text);
		l.setFont(l.getFont().deriveFont(Math.max(11f, l.getFont().getSize2D() - 1f)));
		l.setForeground(new Color(0x66, 0x66, 0x66));
		p.add(l, gbc);
	}

	private JButton browse(JTextField target, String title) {
		final JButton b = new JButton("浏览…");
		b.addActionListener(e -> {
			final JFileChooser fc = new JFileChooser();
			fc.setDialogTitle(title);
			fc.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
			final Path current = pathOrNull(target.getText());
			if (current != null && Files.isDirectory(current)) {
				fc.setCurrentDirectory(current.toFile());
			}
			if (fc.showOpenDialog(this) == JFileChooser.APPROVE_OPTION && fc.getSelectedFile() != null) {
				target.setText(fc.getSelectedFile().toString());
			}
		});
		return b;
	}

	// --- configuration -------------------------------------------------------------------

	private void loadFields() {
		repoUrl.setText(config.repoUrl);
		branch.setText(config.branch);
		instanceDir.setText(config.instanceDir);
		final Path defaultInstance = Platform.defaultInstanceDir();
		if (config.instanceDir.isBlank() && defaultInstance != null) {
			instanceDir.setText(defaultInstance.toString());
		}
		cacheDir.setText(config.cacheDir.isBlank() ? Platform.defaultCacheDir().toString() : config.cacheDir);
		rememberToken.setSelected(config.rememberToken);
		token.setText(config.rememberToken ? config.token : "");
	}

	/** Copies the form into the in-memory config; optionally writes it to disk. */
	private void storeFields(boolean write) {
		config.repoUrl = repoUrl.getText().trim();
		config.branch = branch.getText().trim();
		config.instanceDir = instanceDir.getText().trim();
		config.cacheDir = cacheDir.getText().trim();
		config.rememberToken = rememberToken.isSelected();
		config.token = rememberToken.isSelected() ? new String(token.getPassword()).trim() : "";
		if (write) {
			try {
				config.forSaving().save();
				log("配置已保存：%s", GuiConfig.file());
			} catch (Exception e) {
				log(GitLinkLog.Level.WARN, "无法写入配置文件：%s", e.getMessage());
			}
		}
	}

	// --- logging / status ------------------------------------------------------------------

	GitLinkLog.Backend logBackend() {
		return (level, message, throwable) -> {
			log(level, "%s", message);
			if (throwable != null && level != GitLinkLog.Level.INFO) {
				log(level, "    %s: %s", throwable.getClass().getSimpleName(), throwable.getMessage());
			}
		};
	}

	private void log(String format, Object... args) {
		log(GitLinkLog.Level.INFO, format, args);
	}

	private void log(GitLinkLog.Level level, String format, Object... args) {
		final String line = String.format(java.util.Locale.ROOT, format, args);
		final String time = DateTimeFormatter.ofPattern("HH:mm:ss").format(java.time.LocalTime.now());
		final String prefix = level == GitLinkLog.Level.ERROR ? "!" : level == GitLinkLog.Level.WARN ? "?" : " ";
		onEdt(() -> {
			logArea.append(time + " " + prefix + " " + line + "\n");
			logArea.setCaretPosition(logArea.getDocument().getLength());
		});
	}

	private void refreshStateLabel() {
		final Path instance = pathOrNull(instanceDir.getText());
		if (instance == null) {
			stateLabel.setText("实例状态：未选择实例目录");
			return;
		}
		try {
			final LocalState state = LocalState.load(instance);
			stateLabel.setText(state.contentHash() == null || state.files().isEmpty()
					? "实例状态：尚未同步（" + instance + "）"
					: "实例状态：已同步 " + shortHash(state.contentHash()) + "，共 " + state.files().size() + " 个文件（" + instance + "）");
		} catch (Exception e) {
			stateLabel.setText("实例状态：无法读取 .gitlink/managed.json（" + e.getMessage() + "）");
		}
	}

	private void setStage(String stage, int percent) {
		switch (stage) {
			case "clone" -> {
				progress.setIndeterminate(true);
				statusLabel.setText("首次克隆仓库（大仓库可能需要几分钟）…");
			}
			case "fetch" -> {
				progress.setIndeterminate(true);
				statusLabel.setText("拉取远端更新…");
			}
			case "cleanup" -> {
				progress.setIndeterminate(true);
				statusLabel.setText("清理上次遗留的旧文件…");
			}
			case "verify" -> {
				progress.setIndeterminate(false);
				progress.setValue(percent);
				statusLabel.setText("校验仓库文件…");
			}
			case "apply" -> {
				progress.setIndeterminate(false);
				progress.setValue(percent);
				statusLabel.setText("导入到实例…");
			}
			default -> statusLabel.setText(stage);
		}
	}

	private void setBusy(boolean value) {
		busy.set(value);
		onEdt(() -> {
			for (JComponent c : new JComponent[] { repoUrl, branch, token, rememberToken, instanceDir, cacheDir, pullButton,
					checkButton, saveButton, openButton, clearCacheButton }) {
				c.setEnabled(!value);
			}
			getRootPane().setCursor(value ? Cursor.getPredefinedCursor(Cursor.WAIT_CURSOR) : null);
			if (!value) {
				progress.setIndeterminate(false);
				progress.setValue(0);
				statusLabel.setText("就绪");
			}
		});
	}

	// --- operations ------------------------------------------------------------------------

	private Inputs inputsOrNull() {
		final String url = repoUrl.getText().trim();
		if (url.isEmpty()) {
			return fail("请先填写远端仓库地址。");
		}
		if (url.startsWith("git@") || url.startsWith("ssh://")) {
			return fail("不支持 SSH 地址，请使用 https://github.com/<用户名>/<仓库>.git。");
		}
		if (!url.startsWith("http://") && !url.startsWith("https://")) {
			return fail("仓库地址需要以 https:// 开头，例如 https://github.com/user/repo.git");
		}
		if (branch.getText().trim().isEmpty()) {
			return fail("请填写分支名（服务端默认为 dist）。");
		}
		final Path instance = pathOrNull(instanceDir.getText());
		if (instance == null || !Files.isDirectory(instance)) {
			return fail("游戏实例目录不存在，请选择包含 mods/ 的实例目录。");
		}
		if (!SyncService.looksLikeGameDir(instance)) {
			final int answer = JOptionPane.showConfirmDialog(this,
					"该目录看起来不是 Minecraft 实例目录（没有 mods、versions、options.txt 等标记）。\n"
							+ "GitLink 只会写入 mods/、config/、resourcepacks/、shaderpacks/。\n仍要使用该目录吗？",
					"确认实例目录", JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE);
			if (answer != JOptionPane.YES_OPTION) {
				return null;
			}
		}
		if (cacheDir.getText().trim().isEmpty()) {
			cacheDir.setText(Platform.defaultCacheDir().toString());
		}
		final Path cache = pathOrNull(cacheDir.getText());
		if (cache == null) {
			return fail("缓存目录路径无效。");
		}
		storeFields(false);
		final Inputs inputs = new Inputs(url, branch.getText().trim(), new String(token.getPassword()).trim(), config.expectedContentHash,
				instance, cache);
		currentInputs.set(inputs);
		return inputs;
	}

	private Inputs fail(String message) {
		JOptionPane.showMessageDialog(this, message, "GitLink", JOptionPane.ERROR_MESSAGE);
		return null;
	}

	/** Body of a background operation; checked exceptions reach the shared error handler. */
	@FunctionalInterface
	private interface Operation {
		void run() throws Exception;
	}

	private void run(String what, Operation action) {
		final Inputs in = inputsOrNull();
		if (in == null) {
			return;
		}
		if (!busy.compareAndSet(false, true)) {
			return;
		}
		setBusy(true);
		worker.submit(() -> {
			try {
				action.run();
			} catch (Throwable t) {
				log(GitLinkLog.Level.ERROR, "%s失败：%s", what, t.toString());
				onEdt(() -> JOptionPane.showMessageDialog(this, what + "失败：\n\n" + SyncService.describe(t), "GitLink",
						JOptionPane.ERROR_MESSAGE));
			} finally {
				setBusy(false);
			}
		});
	}

	private void checkUpdate() {
		run("检查更新", () -> {
			final Inputs in = currentInputs.get();
			final SyncService service = new SyncService(in.instance(), in.cache(), config.keepBackups);
			final Prepared prepared = service.prepare(in.repoUrl(), in.branch(), in.token(), in.expectedHash(), this::setStage);
			onEdt(() -> showPrepared(prepared));
			if (prepared.alreadyCurrent()) {
				onEdt(() -> JOptionPane.showMessageDialog(this, "实例已是最新（快照 " + shortHash(prepared.manifest().contentHash()) + "），无需导入。",
						"GitLink", JOptionPane.INFORMATION_MESSAGE));
			} else {
				log("有 %d 项变更待导入（%s）", prepared.plan().actions().size(), describeChanges(prepared.plan().actions()));
			}
		});
	}

	private void pull() {
		run("拉取", () -> {
			final Inputs in = currentInputs.get();
			final SyncService service = new SyncService(in.instance(), in.cache(), config.keepBackups);
			final Prepared prepared = service.prepare(in.repoUrl(), in.branch(), in.token(), in.expectedHash(), this::setStage);
			onEdt(() -> showPrepared(prepared));
			log("远端：%s（%s）", describe(prepared.manifest()), prepared.commitId().substring(0, 12));
			log("缓存目录：%s", service.repoDirFor(in.repoUrl()));
			final SyncService.Outcome outcome = service.apply(prepared, p -> confirmOnEdt(p), this::setStage);
			if (outcome.cancelled()) {
				log("用户取消了导入，实例未改动。");
				return;
			}
			onEdt(this::refreshStateLabel);
			final String title;
			if (outcome.alreadyCurrent()) {
				title = "实例已是最新（快照 " + shortHash(prepared.manifest().contentHash()) + "）。";
				log(title);
			} else {
				final ApplyResult r = outcome.apply();
				final String summary = "导入完成：" + describeChanges(prepared.plan().actions()) + "，共 "
						+ human(prepared.plan().bytesToDownload()) + "。";
				final StringBuilder sb = new StringBuilder(summary);
				if (prepared.plan().requiresRestart()) {
					sb.append("\n\n模组有变化：请（重新）启动游戏。");
				} else {
					sb.append("\n\n仅更新了配置/资源包/光影，无需重启。");
				}
				if (r.backupDir() != null) {
					sb.append("\n被替换/移除的旧文件已备份到：").append(r.backupDir());
					log("旧文件备份：%s", r.backupDir());
				}
				if (!r.retired().isEmpty()) {
					sb.append("\n").append(r.retired().size()).append(" 个旧文件正被游戏占用，已改名，关闭游戏后再次拉取即会清理。");
					log(GitLinkLog.Level.WARN, "%d 个文件被占用，已改名为 *.gitlink-old", r.retired().size());
				}
				title = sb.toString();
				log(summary);
			}
			onEdt(() -> JOptionPane.showMessageDialog(this, title, "GitLink", JOptionPane.INFORMATION_MESSAGE));
		});
	}

	private boolean confirmOnEdt(Prepared prepared) {
		final AtomicBoolean answer = new AtomicBoolean(false);
		try {
			SwingUtilities.invokeAndWait(() -> {
				final List<SyncAction> destructive = prepared.plan().actions().stream()
						.filter(a -> a.type() == ActionType.REMOVE || a.type() == ActionType.REPLACE_UNMANAGED).toList();
				if (destructive.isEmpty()) {
					answer.set(true);
					return;
				}
				final StringBuilder sb = new StringBuilder("本次导入会移除或替换 " + destructive.size() + " 个已有文件：\n\n");
				for (int i = 0; i < destructive.size() && i < 10; i++) {
					final SyncAction a = destructive.get(i);
					sb.append("  ").append(label(a.type())).append("  ").append(a.file()).append('\n');
				}
				if (destructive.size() > 10) {
					sb.append("  … 等共 ").append(destructive.size()).append(" 个\n");
				}
				sb.append("\n这些文件会先备份到 实例/.gitlink/backup/。是否继续？");
				answer.set(JOptionPane.showConfirmDialog(this, sb.toString(), "确认导入", JOptionPane.YES_NO_OPTION,
						JOptionPane.WARNING_MESSAGE) == JOptionPane.YES_OPTION);
			});
		} catch (Exception e) {
			log(GitLinkLog.Level.WARN, "无法显示确认对话框：%s", e.toString());
		}
		return answer.get();
	}

	private void showPrepared(Prepared prepared) {
		planModel.setRowCount(0);
		for (SyncAction a : prepared.plan().actions()) {
			planModel.addRow(new Object[] { label(a.type()), a.file(), a.entry() == null ? "—" : human(a.entry().size()) });
		}
		manifestLabel.setText(describe(prepared.manifest()));
		if (prepared.plan().actions().isEmpty()) {
			planModel.addRow(new Object[] { "—", "实例已与仓库一致，无需变更", "" });
		}
	}

	private static String label(ActionType type) {
		return switch (type) {
			case ADD -> "新增";
			case UPDATE -> "更新";
			case REPLACE_UNMANAGED -> "替换(非GitLink管理)";
			case REMOVE -> "移除";
		};
	}

	private static String describe(SyncManifest m) {
		final String when = formatWhen(m.generatedAt());
		final long mods = m.mods().stream().filter(e -> e.isShipped()).count();
		final long packs = m.resourcepacks().stream().filter(e -> e.isShipped()).count();
		final long shaders = m.shaderpacks().stream().filter(e -> e.isShipped()).count();
		final long configs = m.configs().stream().filter(e -> e.isShipped()).count();
		return "Minecraft " + m.mcVersion() + " · 模组 " + mods + " · 资源包 " + packs + " · 光影 " + shaders + " · 配置 " + configs
				+ (when.isBlank() ? "" : " · 发布于 " + when)
				+ " · 快照 " + shortHash(m.contentHash());
	}

	private static String formatWhen(String iso) {
		if (iso == null || iso.isBlank()) {
			return "";
		}
		try {
			return OffsetDateTime.parse(iso).atZoneSameInstant(ZoneId.systemDefault())
					.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"));
		} catch (RuntimeException e) {
			return iso;
		}
	}

	private static String describeChanges(List<SyncAction> actions) {
		long add = 0, update = 0, replace = 0, remove = 0;
		for (SyncAction a : actions) {
			switch (a.type()) {
				case ADD -> add++;
				case UPDATE -> update++;
				case REPLACE_UNMANAGED -> replace++;
				case REMOVE -> remove++;
			}
		}
		final StringBuilder sb = new StringBuilder();
		sep(sb, add, "新增");
		sep(sb, update, "更新");
		sep(sb, replace, "替换");
		sep(sb, remove, "移除");
		return sb.length() == 0 ? "无变更" : sb.toString();
	}

	private static void sep(StringBuilder sb, long n, String name) {
		if (n == 0) {
			return;
		}
		if (sb.length() > 0) {
			sb.append("，");
		}
		sb.append(name).append(' ').append(n);
	}

	private static String human(long bytes) {
		if (bytes < 0) {
			return "—";
		}
		if (bytes < 1024) {
			return bytes + " B";
		}
		if (bytes < 1024 * 1024) {
			return String.format(java.util.Locale.ROOT, "%.0f KB", bytes / 1024.0);
		}
		return String.format(java.util.Locale.ROOT, "%.1f MB", bytes / 1024.0 / 1024.0);
	}

	private static String shortHash(String hash) {
		return hash == null || hash.isBlank() ? "—" : hash.substring(0, Math.min(12, hash.length()));
	}

	private void openInstance() {
		final Path instance = pathOrNull(instanceDir.getText());
		if (instance == null || !Files.isDirectory(instance)) {
			fail("实例目录不存在。");
			return;
		}
		try {
			Platform.openInFileManager(instance);
		} catch (Exception e) {
			JOptionPane.showMessageDialog(this, e.getMessage(), "GitLink", JOptionPane.WARNING_MESSAGE);
		}
	}

	private void clearCache() {
		final Path cache = pathOrNull(cacheDir.getText());
		if (cache == null || !Files.isDirectory(cache)) {
			JOptionPane.showMessageDialog(this, "缓存目录为空或不存在，无需清理。", "GitLink", JOptionPane.INFORMATION_MESSAGE);
			return;
		}
		if (JOptionPane.showConfirmDialog(this, "将删除缓存目录中的全部下载内容：\n" + cache + "\n（不影响游戏实例）\n\n是否继续？", "清空缓存",
				JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE) != JOptionPane.YES_OPTION) {
			return;
		}
		if (!busy.compareAndSet(false, true)) {
			return;
		}
		setBusy(true);
		worker.submit(() -> {
			try {
				SyncService.clearCache(cache);
				log("缓存已清空：%s", cache);
			} catch (Exception e) {
				log(GitLinkLog.Level.ERROR, "清空缓存失败：%s", e.toString());
				onEdt(() -> JOptionPane.showMessageDialog(this, "清空缓存失败：\n" + e.getMessage(), "GitLink", JOptionPane.ERROR_MESSAGE));
			} finally {
				setBusy(false);
			}
		});
	}

	/** Strips the quotes Windows "Copy as path" adds. */
	private static Path pathOrNull(String text) {
		if (text == null) {
			return null;
		}
		String t = text.trim();
		if (t.length() >= 2 && t.startsWith("\"") && t.endsWith("\"")) {
			t = t.substring(1, t.length() - 1);
		}
		if (t.isEmpty()) {
			return null;
		}
		try {
			return Path.of(t);
		} catch (RuntimeException e) {
			return null;
		}
	}

	private void onEdt(Runnable r) {
		if (SwingUtilities.isEventDispatchThread()) {
			r.run();
		} else {
			SwingUtilities.invokeLater(r);
		}
	}

	private void requestClose() {
		if (busy.get() && JOptionPane.showConfirmDialog(this, "同步仍在进行，现在退出可能导致实例处于半完成状态。确定退出吗？", "GitLink",
				JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE) != JOptionPane.YES_OPTION) {
			return;
		}
		worker.shutdownNow();
		dispose();
		System.exit(0);
	}

	// --- screenshot mode (used by the build to produce a preview without a display) --------

	/** Fills the window with sample content so a screenshot shows what a real session looks like. */
	private void fillDemo() {
		repoUrl.setText("https://github.com/example-server/gitlink-dist.git");
		branch.setText("dist");
		instanceDir.setText(Platform.isWindows() ? "C:\\Users\\steve\\AppData\\Roaming\\.minecraft" : "/home/steve/.minecraft");
		cacheDir.setText(Platform.defaultCacheDir().toString());
		stateLabel.setText("实例状态：已同步 76e1fdad93a7，共 14 个文件");
		manifestLabel.setText("Minecraft 26.4 · 模组 12 · 资源包 1 · 光影 1 · 配置 3 · 发布于 2026-12-19 15:40 · 快照 9c41be02d1aa");
		for (Object[] r : new Object[][] {
				{ "更新", "mods/fabric-api-0.170.0+26.4.jar", 2_412_311L },
				{ "新增", "mods/jei-26.4.1.2.jar", 1_384_220L },
				{ "新增", "mods/lithium-0.18.1.jar", 812_004L },
				{ "替换(非GitLink管理)", "config/servercore.toml", 3_201L },
				{ "移除", "mods/old-mod-1.0.jar", -1L },
				{ "更新", "shaderpacks/bsl-v8.2.1.zip", 1_120_556L } }) {
			planModel.addRow(new Object[] { r[0], r[1], (Long) r[2] < 0 ? "—" : human((Long) r[2]) });
		}
		log("远端：Minecraft 26.4 · 模组 12 · 快照 9c41be02d1aa");
		log("缓存目录：%s", Platform.defaultCacheDir().resolve("9c41be02d1aaf0e3"));
		log("有 6 项变更待导入（更新 2，替换 1，新增 2，移除 1）");
	}

	void capture(Path file, boolean demo) throws Exception {
		if (demo) {
			fillDemo();
		}
		setVisible(true);
		final Timer timer = new Timer(900, e -> {
			final BufferedImage img = new BufferedImage(getWidth(), getHeight(), BufferedImage.TYPE_INT_ARGB);
			final Graphics2D g = img.createGraphics();
			paint(g);
			g.dispose();
			try {
				ImageIO.write(img, "png", file.toFile());
				System.out.println("screenshot written: " + file);
			} catch (Exception ex) {
				ex.printStackTrace();
			}
			dispose();
		});
		timer.setRepeats(false);
		timer.start();
	}
}
