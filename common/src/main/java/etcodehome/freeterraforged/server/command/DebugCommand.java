package etcodehome.freeterraforged.server.command;

import java.util.Locale;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.DynamicCommandExceptionType;
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType;

import etcodehome.freeterraforged.FTFCommon;
import etcodehome.freeterraforged.network.FlowFieldDebugTogglePayload;
import etcodehome.freeterraforged.server.preset.ActivePresetSnapshotService;
import etcodehome.freeterraforged.server.preset.ActivePresetSnapshotService.ActivePreset;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.server.level.ServerPlayer;

/** Operator-only debug commands for FreeTerraForged. */
public final class DebugCommand {
	private static final String KEY = FTFCommon.MOD_ID + ".commands.debug.";
	private static final SimpleCommandExceptionType ERROR_PLAYER_ONLY = new SimpleCommandExceptionType(
		Component.translatableWithFallback(KEY + "player_only", "This command can only be used by a player")
	);
	private static final SimpleCommandExceptionType ERROR_NOT_FTF = new SimpleCommandExceptionType(
		Component.translatableWithFallback(KEY + "not_ftf", "No loaded FreeTerraForged dimension has an active preset")
	);
	private static final DynamicCommandExceptionType ERROR_RELOAD_FAILED = new DynamicCommandExceptionType(
		msg -> Component.translatableWithFallback(KEY + "reload_failed", "Failed to reload geology: %s", msg)
	);

	private DebugCommand() {
	}

	public static LiteralArgumentBuilder<CommandSourceStack> build() {
		return Commands.literal("debug")
			.requires(source -> source.hasPermission(2))
			.then(Commands.literal("flow")
				.requires(source -> source.hasPermission(2))
				.executes(context -> toggleFlowDebug(context.getSource()))
			)
			.then(Commands.literal("reloadgeology")
				.requires(source -> source.hasPermission(2))
				.executes(context -> reloadGeology(context.getSource()))
			);
	}

	private static int toggleFlowDebug(CommandSourceStack source) throws CommandSyntaxException {
		ServerPlayer player = source.getPlayer();
		if (player == null) {
			throw ERROR_PLAYER_ONLY.create();
		}
		player.connection.send(new ClientboundCustomPayloadPacket(FlowFieldDebugTogglePayload.INSTANCE));
		return Command.SINGLE_SUCCESS;
	}

	private static int reloadGeology(CommandSourceStack source) throws CommandSyntaxException {
		ActivePreset active = ActivePresetSnapshotService.find(source);
		GeneratorContext ctx = active == null ? null : active.state().generatorContext();
		if (active == null || ctx == null) {
			throw ERROR_NOT_FTF.create();
		}
		ServerPlayer player = source.getPlayer();
		BlockPos origin = player != null && player.serverLevel() == active.level()
			? player.blockPosition()
			: active.level().getSharedSpawnPos();
		try {
			var result = GeologyReloadService.reloadAndRepaint(active.level(), ctx, origin);
			String summary = String.format(Locale.ROOT,
				"Reloaded geology from %s (creviceShading=%.2f): updated %,d blocks across %d/%d chunks in %d ms",
				result.presetFile().getFileName(),
				result.creviceShading(),
				result.blocksUpdated(),
				result.chunksModified(),
				result.chunksScanned(),
				result.elapsedMs()
			);
			source.sendSuccess(() -> Component.literal(summary), true);
			return Command.SINGLE_SUCCESS;
		} catch (Exception e) {
			FTFCommon.LOGGER.warn("Failed to reload geology", e);
			throw ERROR_RELOAD_FAILED.create(e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
		}
	}
}
