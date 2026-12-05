package com.example.areaminer;

import static com.mojang.brigadier.arguments.IntegerArgumentType.getInteger;
import static com.mojang.brigadier.arguments.IntegerArgumentType.integer;
import static net.fabricmc.fabric.api.client.command.v2.ClientCommandManager.argument;
import static net.fabricmc.fabric.api.client.command.v2.ClientCommandManager.literal;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.tree.LiteralCommandNode;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.event.player.AttackBlockCallback;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.minecraft.client.MinecraftClient;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;

public class AreaMinerClient implements ClientModInitializer {
    private static boolean wandEnabled = true;

    @Override
    public void onInitializeClient() {
        ClientTickEvents.END_CLIENT_TICK.register(AreaMiner::tick);
        registerWand();
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> registerCommands(dispatcher));
    }

    /** Wooden axe wand: left-click a block = corner 1, right-click a block = corner 2. */
    private static void registerWand() {
        AttackBlockCallback.EVENT.register((player, world, hand, pos, direction) -> {
            if (!isWand(player.getStackInHand(hand))) return ActionResult.PASS;
            if (!pos.equals(AreaMiner.getPos1())) AreaMiner.setPos1(pos); // avoid spam while button is held
            return ActionResult.FAIL; // don't actually break the block
        });
        UseBlockCallback.EVENT.register((player, world, hand, hit) -> {
            if (hand != Hand.MAIN_HAND || !isWand(player.getStackInHand(hand))) return ActionResult.PASS;
            BlockPos pos = hit.getBlockPos();
            if (!pos.equals(AreaMiner.getPos2())) AreaMiner.setPos2(pos);
            return ActionResult.FAIL;
        });
    }

    private static boolean isWand(ItemStack stack) {
        return wandEnabled && !AreaMiner.isActive() && stack.isOf(Items.WOODEN_AXE);
    }

    private static BlockPos lookedAtOrFeet() {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.crosshairTarget instanceof BlockHitResult hit && hit.getType() == HitResult.Type.BLOCK) {
            return hit.getBlockPos();
        }
        return mc.player.getBlockPos();
    }

    private static void registerCommands(CommandDispatcher<FabricClientCommandSource> dispatcher) {
        LiteralCommandNode<FabricClientCommandSource> root = dispatcher.register(literal("areaminer")
                .then(literal("pos1")
                        .executes(c -> { AreaMiner.setPos1(lookedAtOrFeet()); return 1; })
                        .then(argument("x", integer()).then(argument("y", integer()).then(argument("z", integer())
                                .executes(c -> {
                                    AreaMiner.setPos1(new BlockPos(getInteger(c, "x"), getInteger(c, "y"), getInteger(c, "z")));
                                    return 1;
                                })))))
                .then(literal("pos2")
                        .executes(c -> { AreaMiner.setPos2(lookedAtOrFeet()); return 1; })
                        .then(argument("x", integer()).then(argument("y", integer()).then(argument("z", integer())
                                .executes(c -> {
                                    AreaMiner.setPos2(new BlockPos(getInteger(c, "x"), getInteger(c, "y"), getInteger(c, "z")));
                                    return 1;
                                })))))
                .then(literal("start").executes(c -> { AreaMiner.start(); return 1; }))
                .then(literal("stop").executes(c -> { AreaMiner.stop("Stopped."); return 1; }))
                .then(literal("status").executes(c -> { AreaMiner.status(); return 1; }))
                .then(literal("clear").executes(c -> { AreaMiner.clear(); return 1; }))
                .then(literal("walk")
                        .then(literal("on").executes(c -> { AreaMiner.setAutoWalk(true); return 1; }))
                        .then(literal("off").executes(c -> { AreaMiner.setAutoWalk(false); return 1; })))
                .then(literal("debug")
                        .then(literal("on").executes(c -> { AreaMiner.setDebug(true); return 1; }))
                        .then(literal("off").executes(c -> { AreaMiner.setDebug(false); return 1; })))
                .then(literal("wand")
                        .then(literal("on").executes(c -> { wandEnabled = true; AreaMiner.msg("Wooden axe wand enabled."); return 1; }))
                        .then(literal("off").executes(c -> { wandEnabled = false; AreaMiner.msg("Wooden axe wand disabled."); return 1; }))));
        dispatcher.register(literal("am").redirect(root));
    }
}
