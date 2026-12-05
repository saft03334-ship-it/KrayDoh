package com.example.areaminer;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import net.minecraft.block.BlockState;
import net.minecraft.block.FluidBlock;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.network.ClientPlayerInteractionManager;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.particle.ParticleTypes;
import net.minecraft.text.Text;
import net.minecraft.util.Hand;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;

/** Selection, mining and walking logic. Everything runs on the client thread. */
public final class AreaMiner {
    private static final long MAX_VOLUME = 1_000_000L;
    private static final int TARGET_TIMEOUT_TICKS = 20 * 20; // give up on a block after 20s
    private static final int STUCK_TICKS = 80;                // give up on a path step after 4s
    private static final int MAX_PATH_FAILURES = 8;
    private static final double REACH_MARGIN = 0.75;          // stay a bit inside real reach

    // selection
    private static BlockPos pos1;
    private static BlockPos pos2;

    // run state
    private static boolean active;
    private static boolean autoWalk = true;
    private static ClientWorld startWorld;
    private static BlockPos target;
    private static int targetTicks;
    private static int idleTicks;
    private static int minedCount;
    private static float lastHealth;
    private static int particleTimer;
    private static final Set<BlockPos> skipped = new HashSet<>();     // server refused / unbreakable
    private static final Set<BlockPos> unreachable = new HashSet<>(); // no path found (cleared on progress)

    // walking state
    private static List<BlockPos> path;
    private static int pathIdx;
    private static int stuckTicks;
    private static int pathFailures;
    private static BlockPos pathGoal;
    private static BlockPos pathBlocker;
    private static int blockerTicks;
    private static boolean keysOwned;
    private static boolean velocityMode; // fallback: move the player directly if the keys have no effect
    private static double lastX = Double.NaN, lastZ;
    private static int noMoveTicks;
    private static int debugTimer;
    private static boolean debug;

    private AreaMiner() {}

    // ------------------------------------------------------------------ selection

    public static boolean isActive() { return active; }
    public static BlockPos getPos1() { return pos1; }
    public static BlockPos getPos2() { return pos2; }

    public static void setPos1(BlockPos p) {
        pos1 = p.toImmutable();
        msg("Position 1 set to " + fmt(pos1) + sizeSuffix());
    }

    public static void setPos2(BlockPos p) {
        pos2 = p.toImmutable();
        msg("Position 2 set to " + fmt(pos2) + sizeSuffix());
    }

    public static void setAutoWalk(boolean on) {
        autoWalk = on;
        if (!on) clearPath(MinecraftClient.getInstance());
        msg("Auto-walk " + (on ? "enabled." : "disabled - only blocks within reach will be mined."));
    }

    public static void setDebug(boolean on) {
        debug = on;
        msg("Debug messages " + (on ? "on." : "off."));
    }

    private static void dbg(String s) {
        if (debug) msg("[debug] " + s);
    }

    public static void clear() {
        stop(null);
        pos1 = null;
        pos2 = null;
        msg("Selection cleared.");
    }

    private static String sizeSuffix() {
        if (pos1 == null || pos2 == null) return "";
        BlockPos mn = min(), mx = max();
        return " - area is " + (mx.getX() - mn.getX() + 1) + " x " + (mx.getY() - mn.getY() + 1)
                + " x " + (mx.getZ() - mn.getZ() + 1) + " (" + volume() + " blocks)";
    }

    private static BlockPos min() {
        return new BlockPos(Math.min(pos1.getX(), pos2.getX()), Math.min(pos1.getY(), pos2.getY()),
                Math.min(pos1.getZ(), pos2.getZ()));
    }

    private static BlockPos max() {
        return new BlockPos(Math.max(pos1.getX(), pos2.getX()), Math.max(pos1.getY(), pos2.getY()),
                Math.max(pos1.getZ(), pos2.getZ()));
    }

    private static long volume() {
        BlockPos mn = min(), mx = max();
        return (long) (mx.getX() - mn.getX() + 1) * (mx.getY() - mn.getY() + 1) * (mx.getZ() - mn.getZ() + 1);
    }

    private static boolean inRegion(BlockPos p) {
        if (pos1 == null || pos2 == null) return false;
        return p.getX() >= Math.min(pos1.getX(), pos2.getX()) && p.getX() <= Math.max(pos1.getX(), pos2.getX())
                && p.getY() >= Math.min(pos1.getY(), pos2.getY()) && p.getY() <= Math.max(pos1.getY(), pos2.getY())
                && p.getZ() >= Math.min(pos1.getZ(), pos2.getZ()) && p.getZ() <= Math.max(pos1.getZ(), pos2.getZ());
    }

    // ------------------------------------------------------------------ start / stop

    public static void start() {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.player == null || mc.world == null) return;
        if (pos1 == null || pos2 == null) {
            msg("Select both corners first (/areaminer pos1, /areaminer pos2, or use the wooden axe wand).");
            return;
        }
        if (volume() > MAX_VOLUME) {
            msg("Area is too big (" + volume() + " blocks, max " + MAX_VOLUME + ").");
            return;
        }
        skipped.clear();
        unreachable.clear();
        Scan initial = scanRemaining(mc.world, mc.player.getEyePos());
        if (initial.remaining() == 0) {
            msg("Nothing to mine in that area - it only contains air, water or unbreakable blocks. Check your two corners.");
            return;
        }
        velocityMode = false;
        target = null;
        targetTicks = 0;
        idleTicks = 0;
        minedCount = 0;
        pathFailures = 0;
        clearPath(mc);
        lastHealth = mc.player.getHealth();
        startWorld = mc.world;
        active = true;
        msg("Mining started: " + initial.remaining() + " blocks to mine"
                + (autoWalk ? ", I'll walk to them myself." : " (auto-walk off).")
                + " /areaminer stop to cancel.");
    }

    /** @param reason message to show, or null for none */
    public static void stop(String reason) {
        boolean was = active;
        active = false;
        target = null;
        MinecraftClient mc = MinecraftClient.getInstance();
        clearPath(mc);
        releaseKeys(mc);
        if (mc.interactionManager != null) mc.interactionManager.cancelBlockBreaking();
        if (was && reason != null) msg(reason);
    }

    public static void status() {
        if (pos1 == null || pos2 == null) {
            msg("No area selected.");
            return;
        }
        msg("Area " + fmt(min()) + " to " + fmt(max()) + sizeSuffix());
        msg(active ? "Mining in progress (" + minedCount + " blocks mined so far)." : "Idle.");
        msg("Auto-walk is " + (autoWalk ? "on" : "off") + ".");
    }

    // ------------------------------------------------------------------ per-tick

    public static void tick(MinecraftClient mc) {
        ClientPlayerEntity player = mc.player;
        ClientWorld world = mc.world;
        ClientPlayerInteractionManager im = mc.interactionManager;
        if (player == null || world == null || im == null) {
            active = false;
            keysOwned = false;
            path = null;
            return;
        }
        if (active) runMiner(mc, player, world, im);

        if (pos1 != null && pos2 != null && ++particleTimer >= 20) {
            particleTimer = 0;
            drawBox(world, player.getEyePos());
        }
    }

    private static void runMiner(MinecraftClient mc, ClientPlayerEntity player, ClientWorld world,
                                 ClientPlayerInteractionManager im) {
        if (world != startWorld) {
            stop("Stopped: world changed.");
            return;
        }
        if (player.getHealth() < lastHealth - 0.01f) {
            stop("Stopped: you took damage.");
            return;
        }
        lastHealth = player.getHealth();
        if (mc.currentScreen != null) { // pause while a menu is open
            releaseKeys(mc);
            return;
        }

        double reach = Math.max(1.0, player.getBlockInteractionRange() - REACH_MARGIN);
        Vec3d eye = player.getEyePos();

        // Validate current target
        if (target != null) {
            BlockState state = world.getBlockState(target);
            if (state.isAir()) {
                minedCount++;
                unreachable.clear();
                releaseTarget(im);
            } else if (!isMineable(world, target, state)) {
                skipped.add(target);
                releaseTarget(im);
            } else if (eye.squaredDistanceTo(Vec3d.ofCenter(target)) > reach * reach) {
                releaseTarget(im);
            } else if (++targetTicks > TARGET_TIMEOUT_TICKS) {
                skipped.add(target); // server keeps rejecting it (protected area, etc.)
                releaseTarget(im);
            }
        }

        // Pick a new one within reach
        if (target == null) {
            target = findTarget(world, eye, reach);
            targetTicks = 0;
        }

        // Mining beats walking
        if (target != null) {
            if (path != null) clearPath(mc);
            releaseKeys(mc);
            idleTicks = 0;
            selectBestTool(player, world.getBlockState(target));
            im.updateBlockBreakingProgress(target, faceToward(eye, target));
            player.swingHand(Hand.MAIN_HAND);
            return;
        }

        // Nothing in reach: walk somewhere useful
        navigate(mc, player, world, im, reach);
    }

    private static void releaseTarget(ClientPlayerInteractionManager im) {
        target = null;
        im.cancelBlockBreaking();
    }

    // ------------------------------------------------------------------ navigation

    private record Scan(long remaining, BlockPos goal) {}

    private static void navigate(MinecraftClient mc, ClientPlayerEntity player, ClientWorld world,
                                 ClientPlayerInteractionManager im, double reach) {
        if (path == null) {
            releaseKeys(mc);
            if (!player.isOnGround()) return; // wait until we land
            if (!autoWalk && ++idleTicks % 20 != 1) return; // passive mode: check about once a second

            Scan scan = scanRemaining(world, player.getEyePos());
            dbg("scan: remaining=" + scan.remaining() + ", next goal="
                    + (scan.goal() == null ? "none" : fmt(scan.goal())));
            if (scan.remaining() == 0) {
                String extra = skipped.isEmpty() ? "" : " (" + skipped.size() + " blocks skipped)";
                stop("Done! Mined " + minedCount + " blocks" + extra + ".");
                return;
            }
            if (!autoWalk) {
                player.sendMessage(Text.literal("[AreaMiner] " + scan.remaining()
                        + " blocks left but out of reach - move closer"), true);
                return;
            }
            if (scan.goal() == null) {
                stop("Can't find a safe way to the remaining " + scan.remaining() + " blocks.");
                return;
            }
            List<BlockPos> p = Pathfinder.find(world, player.getBlockPos(), scan.goal(), reach);
            dbg(p == null ? "pathfinder: no path found" : "pathfinder: path with " + p.size() + " steps");
            if (p == null || p.isEmpty()) {
                unreachable.add(scan.goal());
                if (++pathFailures >= MAX_PATH_FAILURES) {
                    stop("Can't find a path to the remaining blocks. Move closer manually, or use /areaminer walk off.");
                }
                return;
            }
            path = p;
            pathGoal = scan.goal();
            pathIdx = 0;
            stuckTicks = 0;
            pathBlocker = null;
            blockerTicks = 0;
            player.sendMessage(Text.literal("[AreaMiner] Walking " + p.size() + " steps to the next blocks..."), true);
            return;
        }
        followPath(mc, player, world, im);
    }

    private static void followPath(MinecraftClient mc, ClientPlayerEntity player, ClientWorld world,
                                   ClientPlayerInteractionManager im) {
        if (pathBlocker != null && world.getBlockState(pathBlocker).isAir()) {
            minedCount++;
            unreachable.clear();
            pathBlocker = null;
            blockerTicks = 0;
            im.cancelBlockBreaking();
        }

        BlockPos feet = player.getBlockPos();
        int before = pathIdx;
        while (pathIdx < path.size() && feet.equals(path.get(pathIdx))) pathIdx++;
        if (pathIdx >= path.size()) { // arrived
            clearPath(mc);
            return;
        }
        if (pathIdx != before) stuckTicks = 0;
        BlockPos next = path.get(pathIdx);

        double dx = next.getX() + 0.5 - player.getX();
        double dz = next.getZ() + 0.5 - player.getZ();
        if (Math.abs(next.getY() - feet.getY()) > Pathfinder.MAX_DROP + 1 || dx * dx + dz * dz > 16) {
            clearPath(mc); // knocked off course -> replan
            return;
        }

        // Something solid in the way? Mine it (the planner only routes through blocks in the area).
        BlockPos blocker = findBlocker(world, feet, next);
        if (blocker != null) {
            releaseKeys(mc);
            BlockState bs = world.getBlockState(blocker);
            if (!pathMineable(world, blocker, bs)) {
                clearPath(mc);
                return;
            }
            if (++blockerTicks > TARGET_TIMEOUT_TICKS) {
                skipped.add(blocker);
                clearPath(mc);
                return;
            }
            pathBlocker = blocker;
            selectBestTool(player, bs);
            im.updateBlockBreakingProgress(blocker, faceToward(player.getEyePos(), blocker));
            player.swingHand(Hand.MAIN_HAND);
            return;
        }

        // Walk toward the next node
        float targetYaw = (float) (Math.atan2(-dx, dz) * (180.0 / Math.PI));
        float diff = wrapDegrees(targetYaw - player.getYaw());
        player.setYaw(player.getYaw() + Math.max(-45f, Math.min(45f, diff)));
        boolean forward = Math.abs(diff) < 60f;
        boolean jump = next.getY() > feet.getY() && player.isOnGround();

        if (velocityMode) {
            releaseKeys(mc);
            double dist = Math.sqrt(dx * dx + dz * dz);
            if (forward && dist > 1.0e-4) {
                double speed = Math.min(0.2, dist); // about normal walking speed
                player.setVelocity(dx / dist * speed, jump ? 0.42 : player.getVelocity().y, dz / dist * speed);
            }
        } else {
            setKeys(mc, forward, jump);
            // If the movement keys don't actually move the player, fall back to direct movement.
            if (forward && !Double.isNaN(lastX) && !player.horizontalCollision) {
                double moved = Math.hypot(player.getX() - lastX, player.getZ() - lastZ);
                noMoveTicks = moved < 0.01 ? noMoveTicks + 1 : 0;
                if (noMoveTicks > 15) {
                    velocityMode = true;
                    dbg("movement keys had no effect - switching to direct movement");
                }
            } else {
                noMoveTicks = 0;
            }
        }
        lastX = player.getX();
        lastZ = player.getZ();

        player.sendMessage(Text.literal("[AreaMiner] Walking: step " + (pathIdx + 1) + "/" + path.size()), true);
        if (debug && ++debugTimer % 20 == 0) {
            dbg("pos=" + fmt(feet) + " next=" + fmt(next) + " mode=" + (velocityMode ? "direct" : "keys")
                    + " forward=" + forward + " stuck=" + stuckTicks);
        }

        if (++stuckTicks > STUCK_TICKS) {
            if (pathGoal != null) unreachable.add(pathGoal);
            clearPath(mc);
            if (++pathFailures >= MAX_PATH_FAILURES) stop("Got stuck while walking - stopping.");
        }
    }

    /** First solid cell that must be cleared to move from feet to next, or null. */
    private static BlockPos findBlocker(ClientWorld world, BlockPos feet, BlockPos next) {
        int base = Math.max(feet.getY(), next.getY());
        BlockPos.Mutable p = new BlockPos.Mutable();
        for (int y = base; y <= base + 1; y++) {
            p.set(next.getX(), y, next.getZ());
            if (blocks(world, p)) return p.toImmutable();
        }
        if (next.getY() > feet.getY()) { // headroom for the jump
            p.set(feet.getX(), feet.getY() + 2, feet.getZ());
            if (blocks(world, p)) return p.toImmutable();
        }
        return null;
    }

    private static boolean blocks(ClientWorld w, BlockPos p) {
        return !w.getBlockState(p).getCollisionShape(w, p).isEmpty();
    }

    private static void clearPath(MinecraftClient mc) {
        boolean wasBreaking = pathBlocker != null;
        path = null;
        pathGoal = null;
        pathBlocker = null;
        pathIdx = 0;
        stuckTicks = 0;
        blockerTicks = 0;
        lastX = Double.NaN;
        noMoveTicks = 0;
        releaseKeys(mc);
        if (wasBreaking && mc.interactionManager != null) mc.interactionManager.cancelBlockBreaking();
    }

    private static void setKeys(MinecraftClient mc, boolean forward, boolean jump) {
        mc.options.forwardKey.setPressed(forward);
        mc.options.jumpKey.setPressed(jump);
        keysOwned = true;
    }

    private static void releaseKeys(MinecraftClient mc) {
        if (!keysOwned) return;
        mc.options.forwardKey.setPressed(false);
        mc.options.jumpKey.setPressed(false);
        keysOwned = false;
    }

    private static float wrapDegrees(float a) {
        a %= 360f;
        if (a >= 180f) a -= 360f;
        if (a < -180f) a += 360f;
        return a;
    }

    /** Used by the pathfinder: can this solid block be mined as part of a route? */
    static boolean pathMineable(ClientWorld world, BlockPos pos, BlockState state) {
        return inRegion(pos) && isMineable(world, pos, state) && !skipped.contains(pos);
    }

    // ------------------------------------------------------------------ helpers

    private static boolean isMineable(ClientWorld world, BlockPos pos, BlockState state) {
        if (state.isAir()) return false;
        if (state.getBlock() instanceof FluidBlock) return false;
        return state.getHardness(world, pos) >= 0; // skips bedrock, barriers, etc.
    }

    /** Highest reachable block first, nearest first within the same height. */
    private static BlockPos findTarget(ClientWorld world, Vec3d eye, double reach) {
        BlockPos mn = min(), mx = max();
        int r = (int) Math.ceil(reach);
        int ex = (int) Math.floor(eye.x), ey = (int) Math.floor(eye.y), ez = (int) Math.floor(eye.z);
        int x0 = Math.max(mn.getX(), ex - r), x1 = Math.min(mx.getX(), ex + r);
        int y0 = Math.max(mn.getY(), ey - r), y1 = Math.min(mx.getY(), ey + r);
        int z0 = Math.max(mn.getZ(), ez - r), z1 = Math.min(mx.getZ(), ez + r);
        if (x0 > x1 || y0 > y1 || z0 > z1) return null;

        double reachSq = reach * reach;
        BlockPos best = null;
        double bestScore = -Double.MAX_VALUE;
        BlockPos.Mutable p = new BlockPos.Mutable();
        for (int x = x0; x <= x1; x++) {
            for (int y = y0; y <= y1; y++) {
                for (int z = z0; z <= z1; z++) {
                    double d = eye.squaredDistanceTo(x + 0.5, y + 0.5, z + 0.5);
                    if (d > reachSq) continue;
                    p.set(x, y, z);
                    if (!isMineable(world, p, world.getBlockState(p))) continue;
                    if (skipped.contains(p)) continue;
                    double score = y * 100.0 - d;
                    if (score > bestScore) {
                        bestScore = score;
                        best = p.toImmutable();
                    }
                }
            }
        }
        return best;
    }

    /** Counts what's left in the area and picks the next block to walk toward (highest, then nearest). */
    private static Scan scanRemaining(ClientWorld world, Vec3d eye) {
        BlockPos mn = min(), mx = max();
        BlockPos.Mutable p = new BlockPos.Mutable();
        long n = 0;
        BlockPos best = null;
        double bestScore = -Double.MAX_VALUE;
        for (int y = mx.getY(); y >= mn.getY(); y--) {
            for (int x = mn.getX(); x <= mx.getX(); x++) {
                for (int z = mn.getZ(); z <= mx.getZ(); z++) {
                    p.set(x, y, z);
                    if (!isMineable(world, p, world.getBlockState(p)) || skipped.contains(p)) continue;
                    n++;
                    if (unreachable.contains(p)) continue;
                    double score = y * 1.0e8 - eye.squaredDistanceTo(x + 0.5, y + 0.5, z + 0.5);
                    if (score > bestScore) {
                        bestScore = score;
                        best = p.toImmutable();
                    }
                }
            }
        }
        return new Scan(n, best);
    }

    private static void selectBestTool(ClientPlayerEntity player, BlockState state) {
        PlayerInventory inv = player.getInventory();
        int best = inv.getSelectedSlot();
        float bestSpeed = inv.getStack(best).getMiningSpeedMultiplier(state);
        for (int i = 0; i < 9; i++) {
            float s = inv.getStack(i).getMiningSpeedMultiplier(state);
            if (s > bestSpeed + 0.01f) {
                best = i;
                bestSpeed = s;
            }
        }
        if (best != inv.getSelectedSlot()) inv.setSelectedSlot(best);
    }

    private static Direction faceToward(Vec3d eye, BlockPos pos) {
        double dx = eye.x - (pos.getX() + 0.5);
        double dy = eye.y - (pos.getY() + 0.5);
        double dz = eye.z - (pos.getZ() + 0.5);
        double ax = Math.abs(dx), ay = Math.abs(dy), az = Math.abs(dz);
        if (ay >= ax && ay >= az) return dy > 0 ? Direction.UP : Direction.DOWN;
        if (ax >= az) return dx > 0 ? Direction.EAST : Direction.WEST;
        return dz > 0 ? Direction.SOUTH : Direction.NORTH;
    }

    // ------------------------------------------------------------------ visualisation

    private static void drawBox(ClientWorld w, Vec3d eye) {
        BlockPos mn = min(), mx = max();
        double x0 = mn.getX(), y0 = mn.getY(), z0 = mn.getZ();
        double x1 = mx.getX() + 1, y1 = mx.getY() + 1, z1 = mx.getZ() + 1;
        edge(w, eye, x0, y0, z0, x1, y0, z0);
        edge(w, eye, x0, y0, z1, x1, y0, z1);
        edge(w, eye, x0, y0, z0, x0, y0, z1);
        edge(w, eye, x1, y0, z0, x1, y0, z1);
        edge(w, eye, x0, y1, z0, x1, y1, z0);
        edge(w, eye, x0, y1, z1, x1, y1, z1);
        edge(w, eye, x0, y1, z0, x0, y1, z1);
        edge(w, eye, x1, y1, z0, x1, y1, z1);
        edge(w, eye, x0, y0, z0, x0, y1, z0);
        edge(w, eye, x1, y0, z0, x1, y1, z0);
        edge(w, eye, x0, y0, z1, x0, y1, z1);
        edge(w, eye, x1, y0, z1, x1, y1, z1);
    }

    private static void edge(ClientWorld w, Vec3d eye, double ax, double ay, double az,
                             double bx, double by, double bz) {
        double len = Math.sqrt((bx - ax) * (bx - ax) + (by - ay) * (by - ay) + (bz - az) * (bz - az));
        int steps = (int) Math.max(1, Math.min(Math.round(len), 32));
        for (int i = 0; i <= steps; i++) {
            double t = (double) i / steps;
            double x = ax + (bx - ax) * t, y = ay + (by - ay) * t, z = az + (bz - az) * t;
            if (eye.squaredDistanceTo(x, y, z) > 64 * 64) continue;
            w.addParticleClient(ParticleTypes.END_ROD, x, y, z, 0, 0, 0);
        }
    }

    // ------------------------------------------------------------------ chat

    private static String fmt(BlockPos p) {
        return "(" + p.getX() + ", " + p.getY() + ", " + p.getZ() + ")";
    }

    static void msg(String s) {
        ClientPlayerEntity p = MinecraftClient.getInstance().player;
        if (p != null) p.sendMessage(Text.literal("[AreaMiner] " + s), false);
    }
}
