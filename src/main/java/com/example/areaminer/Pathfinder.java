package com.example.areaminer;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;

import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;

/**
 * Small A* pathfinder over "standing positions" (the block the player's feet are in).
 *
 * Moves: walk (4 directions), step up 1, drop up to {@link #MAX_DROP}. Blocks that belong to the
 * mining area may be tunnelled through (at extra cost); the executor mines them when it gets there.
 * Pathing ends at the first position from which the goal block is within reach.
 */
final class Pathfinder {
    static final int MAX_NODES = 8000;
    static final int MAX_RANGE = 96;
    static final int MAX_DROP = 3;
    static final int MINE_COST = 3;
    private static final double EYE_HEIGHT = 1.62;
    private static final int[][] DIRS = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};

    /** Blocks we never walk into / stand on. (Lava and water are rejected via the fluid check.) */
    private static final Set<Block> HAZARDS = Set.of(
            Blocks.MAGMA_BLOCK, Blocks.CACTUS, Blocks.CAMPFIRE, Blocks.SOUL_CAMPFIRE,
            Blocks.SWEET_BERRY_BUSH, Blocks.FIRE, Blocks.SOUL_FIRE, Blocks.POWDER_SNOW,
            Blocks.COBWEB, Blocks.WITHER_ROSE, Blocks.NETHER_PORTAL, Blocks.END_PORTAL);

    private Pathfinder() {}

    private static final class Node {
        final int x, y, z;
        double g = Double.MAX_VALUE;
        Node parent;
        boolean closed;

        Node(int x, int y, int z) {
            this.x = x;
            this.y = y;
            this.z = z;
        }
    }

    private record Entry(Node node, double f) {}

    /** @return nodes to walk through (start excluded), or null if no path was found. */
    static List<BlockPos> find(ClientWorld world, BlockPos start, BlockPos goalBlock, double reach) {
        return new Search(world, start, goalBlock, reach).run();
    }

    private static final class Search {
        final ClientWorld w;
        final BlockPos start;
        final double gx, gy, gz, reach;
        final Map<Long, Node> nodes = new HashMap<>();
        final PriorityQueue<Entry> open = new PriorityQueue<>(Comparator.comparingDouble(Entry::f));
        final BlockPos.Mutable mut = new BlockPos.Mutable();

        Search(ClientWorld w, BlockPos start, BlockPos goal, double reach) {
            this.w = w;
            this.start = start;
            this.reach = reach;
            this.gx = goal.getX() + 0.5;
            this.gy = goal.getY() + 0.5;
            this.gz = goal.getZ() + 0.5;
        }

        List<BlockPos> run() {
            Node s = new Node(start.getX(), start.getY(), start.getZ());
            s.g = 0;
            nodes.put(BlockPos.asLong(s.x, s.y, s.z), s);
            open.add(new Entry(s, h(s)));
            int expanded = 0;
            while (!open.isEmpty() && expanded < MAX_NODES) {
                Node n = open.poll().node();
                if (n.closed) continue;
                n.closed = true;
                expanded++;
                if (distSq(n) <= reach * reach) return reconstruct(n);
                expand(n);
            }
            return null;
        }

        double distSq(Node n) {
            double dx = n.x + 0.5 - gx, dy = n.y + EYE_HEIGHT - gy, dz = n.z + 0.5 - gz;
            return dx * dx + dy * dy + dz * dz;
        }

        double h(Node n) {
            return Math.max(0, Math.sqrt(distSq(n)) - reach);
        }

        List<BlockPos> reconstruct(Node end) {
            List<BlockPos> out = new ArrayList<>();
            for (Node n = end; n != null && n.parent != null; n = n.parent) {
                out.add(new BlockPos(n.x, n.y, n.z));
            }
            Collections.reverse(out);
            return out;
        }

        void expand(Node n) {
            for (int[] d : DIRS) {
                int nx = n.x + d[0], nz = n.z + d[1];

                // Step up one block
                if (isGround(nx, n.y, nz)) {
                    int a = cell(nx, n.y + 1, nz);
                    int b = cell(nx, n.y + 2, nz);
                    int c = cell(n.x, n.y + 2, n.z); // headroom for the jump
                    if (a >= 0 && b >= 0 && c >= 0) relax(n, nx, n.y + 1, nz, 2 + a + b + c);
                }

                int c1 = cell(nx, n.y, nz);
                int c2 = cell(nx, n.y + 1, nz);
                if (c1 < 0 || c2 < 0) continue;

                if (isGround(nx, n.y - 1, nz)) {
                    relax(n, nx, n.y, nz, 1 + c1 + c2); // walk (possibly tunnelling)
                } else {
                    for (int k = 1; k <= MAX_DROP; k++) { // walk off an edge and fall
                        int cy = n.y - k;
                        if (cell(nx, cy, nz) != 0) break;
                        if (isGround(nx, cy - 1, nz)) {
                            relax(n, nx, cy, nz, 1 + k);
                            break;
                        }
                    }
                }
            }
        }

        void relax(Node from, int x, int y, int z, double cost) {
            if (Math.abs(x - start.getX()) > MAX_RANGE || Math.abs(z - start.getZ()) > MAX_RANGE
                    || Math.abs(y - start.getY()) > MAX_RANGE) return;
            Node m = nodes.computeIfAbsent(BlockPos.asLong(x, y, z), k -> new Node(x, y, z));
            if (m.closed) return;
            double ng = from.g + cost;
            if (ng < m.g) {
                m.g = ng;
                m.parent = from;
                open.add(new Entry(m, ng + h(m)));
            }
        }

        /** -1 = blocked, 0 = free to walk through, MINE_COST = solid but in the mining area (mine it). */
        int cell(int x, int y, int z) {
            mut.set(x, y, z);
            BlockState s = w.getBlockState(mut);
            if (HAZARDS.contains(s.getBlock())) return -1;
            if (!s.getFluidState().isEmpty()) return -1;
            if (s.getCollisionShape(w, mut).isEmpty()) return 0;
            return AreaMiner.pathMineable(w, mut, s) ? MINE_COST : -1;
        }

        boolean isGround(int x, int y, int z) {
            mut.set(x, y, z);
            BlockState s = w.getBlockState(mut);
            return !HAZARDS.contains(s.getBlock()) && s.getFluidState().isEmpty()
                    && s.isSideSolidFullSquare(w, mut, Direction.UP);
        }
    }
}
