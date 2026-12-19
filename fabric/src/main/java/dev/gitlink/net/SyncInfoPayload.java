package dev.gitlink.net;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.resources.Identifier;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * S2C payload telling a client what it should sync to. Sent on join; the client verifies the
 * repository against {@code contentHash} before touching any file.
 *
 * @param protocolVersion bumped whenever the layout of this payload changes incompatibly
 * @param required         whether the server requires the client mod (Mod Protocol is registered then)
 */
public record SyncInfoPayload(
		int protocolVersion,
		String repoUrl,
		String branch,
		String contentHash,
		String mcVersion,
		String gitlinkVersion,
		boolean required) implements CustomPacketPayload {

	public static final int PROTOCOL_VERSION = 1;

	/** {@code gitlink:sync_info}; createType(String) would force the {@code minecraft} namespace. */
	public static final CustomPacketPayload.Type<SyncInfoPayload> TYPE = new CustomPacketPayload.Type<>(
			Identifier.fromNamespaceAndPath("gitlink", "sync_info"));

	public static final StreamCodec<RegistryFriendlyByteBuf, SyncInfoPayload> STREAM_CODEC = StreamCodec.composite(
			ByteBufCodecs.VAR_INT,
			SyncInfoPayload::protocolVersion,
			ByteBufCodecs.STRING_UTF8,
			SyncInfoPayload::repoUrl,
			ByteBufCodecs.STRING_UTF8,
			SyncInfoPayload::branch,
			ByteBufCodecs.STRING_UTF8,
			SyncInfoPayload::contentHash,
			ByteBufCodecs.STRING_UTF8,
			SyncInfoPayload::mcVersion,
			ByteBufCodecs.STRING_UTF8,
			SyncInfoPayload::gitlinkVersion,
			ByteBufCodecs.BOOL,
			SyncInfoPayload::required,
			SyncInfoPayload::new);

	@Override
	public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
		return TYPE;
	}
}
