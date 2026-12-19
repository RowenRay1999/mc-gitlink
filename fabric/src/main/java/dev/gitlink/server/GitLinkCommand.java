package dev.gitlink.server;

import com.mojang.brigadier.CommandDispatcher;

import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandBuildContext;
import net.minecraft.commands.CommandPermissionLevels;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;

import dev.gitlink.core.publish.ManifestBuilder;

/** {@code /gitlink status|check|publish} — permission level 2 (gamemasters). */
public final class GitLinkCommand {

	private GitLinkCommand() {
	}

	public static void register() {
		CommandRegistrationCallback.EVENT.register(GitLinkCommand::dispatch);
	}

	private static void dispatch(CommandDispatcher<CommandSourceStack> dispatcher, CommandBuildContext context, Commands.CommandSelection selection) {
		dispatcher.register(Commands.literal("gitlink")
				.requires(Commands.hasPermission(CommandPermissionLevels.LEVEL_GAMEMASTERS))
				.then(Commands.literal("status").executes(ctx -> {
					for (String line : ServerSync.statusLines()) {
						ctx.getSource().sendSuccess(() -> Component.literal(line), false);
					}
					return 1;
				}))
				.then(Commands.literal("check").executes(ctx -> {
					try {
						final ManifestBuilder.Built built = ServerSync.preview();
						final var m = built.manifest();
						ctx.getSource().sendSuccess(() -> Component.literal(String.format(
								"manifest: %d mods (%d server-only), %d resource packs, %d shader packs, %d configs; hash %s",
								m.mods().size(), m.mods().stream().filter(e -> !e.isShipped()).count(),
								m.resourcepacks().size(), m.shaderpacks().size(), m.configs().size(),
								ServerSync.shortHash(m.contentHash()))), false);
						for (String warning : built.warnings()) {
							ctx.getSource().sendSuccess(() -> Component.literal("  warning: " + warning).withStyle(ChatFormatting.YELLOW), false);
						}
						return 1;
					} catch (Exception e) {
						ctx.getSource().sendFailure(Component.literal("check failed: " + e.getMessage()));
						return 0;
					}
				}))
				.then(Commands.literal("publish").executes(ctx -> {
					if (ServerSync.isPublishing()) {
						ctx.getSource().sendFailure(Component.literal("a publish is already running"));
						return 0;
					}
					ctx.getSource().sendSuccess(() -> Component.literal("publishing in the background, see the log / run /gitlink status"), true);
					ServerSync.publishAsync(ctx.getSource().getServer());
					return 1;
				})));
	}
}
