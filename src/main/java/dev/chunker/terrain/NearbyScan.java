package dev.chunker.terrain;

import java.util.BitSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Predicate;

import dev.chunker.area.ChunkPos;
import dev.chunker.area.Traversal;

public class NearbyScan {

    private static final int PRIORITY_LIMIT = 128;
    private static final int CHANGE_LIMIT = 4096;
    private static final int MAX_READ_RETRIES = 3;
    private static final int READ_BACKOFF = 180;
    private static final int SCAN_BUDGET = 1024;
    private static final int PREVIEW_TILE = 4;
    private static final int REAL_TILE = 8;
    private final Map<Long, BitSet> visited = new LinkedHashMap<>();
    private final LinkedHashSet<ChunkPos> priority = new LinkedHashSet<>();
    private final Map<ChunkPos, Revision> changes = new LinkedHashMap<>();
    private int x, z, radius;
    private int[] rowReach = { 0 };
    private int tile = PREVIEW_TILE;
    private long cursor, total;

    private record Revision(int readyAt, boolean initial, int retries) {

        private boolean delayed() {
            return retries > MAX_READ_RETRIES;
        }
    }

    public void clear() {
        visited.clear();
        priority.clear();
        changes.clear();
        cursor = 0;
    }

    public void center(int newX, int newZ, int newRadius) {
        center(newX, newZ, newRadius, false);
    }

    public void center(int newX, int newZ, int newRadius, boolean real) {
        int nextTile = real ? REAL_TILE : PREVIEW_TILE;
        if (total > 0 && newRadius == radius && newX == x && newZ == z && nextTile == tile) return;
        cursor = nextTile == tile ? resume(newX, newZ, newRadius) : 0;
        tile = nextTile;
        x = newX;
        z = newZ;
        if (radius != newRadius) {
            radius = newRadius;
            rowReach = new int[radius + 1];
            for (int dz = 0; dz <= radius; dz++) rowReach[dz] = (int) Math.sqrt(radius * radius - dz * dz);
        }
        total = square((radius + reach()) / tile);
        cursor = Math.min(cursor, total);
        visited.keySet()
            .removeIf(key -> {
                int rx = (int) (key >> 32), rz = key.intValue();
                return Math.abs((rx << 5) + 16 - x) > radius + 48 || Math.abs((rz << 5) + 16 - z) > radius + 48;
            });
    }

    private long square(int rings) {
        long side = (2L * rings + 1) * tile;
        return side * side;
    }

    private long resume(int newX, int newZ, int newRadius) {
        int dx = Math.abs(newX - x), dz = Math.abs(newZ - z);
        if (origin(newX) == origin(x) && origin(newZ) == origin(z)) {
            // Moving within the same preview tile keeps the tile traversal order unchanged; only chunks near the
            // circle's edge can become newly visible.
            int margin = radius - newRadius;
            if (margin >= 0 && dx * dx + dz * dz <= margin * margin) return cursor;
            int inner = (int) (radius / Math.sqrt(2)) - reach();
            return inner < 0 ? 0 : Math.min(cursor, square(inner / tile));
        }
        if (cursor < tile * tile) return 0;
        // Skip only complete tile rings that lie inside both the previously completed square and the old scan circle.
        // Because preview tiles are aligned to multiples of four, the player may stand at any corner of their tile.
        int rings = ((int) Math.sqrt(cursor / (tile * tile)) - 1) / 2;
        int completed = rings * tile + tile - 1 - reach();
        int overlap = (int) Math.floor((radius - Math.hypot(dx, dz)) / Math.sqrt(2));
        int covered = Math.min(completed - Math.max(dx, dz), overlap);
        return covered < reach() ? 0 : square((covered - reach()) / tile);
    }

    private int reach() {
        return tile == PREVIEW_TILE ? tile - 1 : tile / 2;
    }

    /**
     * Returns the next chunk to scan without consuming priority entries, refresh requests, or traversal progress.
     */
    public ChunkPos peekTarget() {
        return peekTarget(1);
    }

    public ChunkPos peekTarget(int distance) {
        if (distance < 1) return null;
        for (var pos : priority) {
            if (pos.valid() && contains(pos) && !seen(pos) && --distance == 0) return pos;
        }
        // Do not consume or cross the current tile during speculative preparation.
        return cursor < total ? candidate(false, distance - 1) : null;
    }

    private ChunkPos candidate(boolean advance, int skip) {
        int area = tile * tile;
        var cell = Traversal.spiral(0, 0, cursor / area, false);
        int offset = (int) (cursor % area);
        long start = cursor - offset;
        int left = origin(x) + cell.x() * tile, top = origin(z) + cell.z() * tile;
        int right = Math.min(left + tile - 1, ChunkPos.LIMIT - 1);
        int bottom = Math.min(top + tile - 1, ChunkPos.LIMIT - 1);
        int from = left + offset % tile;
        long regionKey = Long.MIN_VALUE;
        BitSet bits = null;
        // Scanning east then south reuses adjacent chunks needed for 1.7.10 terrain population.
        for (int row = top + offset / tile; row <= bottom; row++, from = left) {
            int dz = Math.abs(row - z);
            if (dz > radius || row < -ChunkPos.LIMIT) continue;
            int first = Math.max(Math.max(from, -ChunkPos.LIMIT), x - rowReach[dz]);
            int last = Math.min(right, x + rowReach[dz]);
            // Real-chunk tiles are centered on the player and may cross Anvil region boundaries on either axis.
            while (first <= last) {
                long key = region(first, row);
                if (key != regionKey) {
                    regionKey = key;
                    bits = visited.get(key);
                }
                int end = Math.min(last, first | 31);
                int index = slot(first, row);
                int next = bits == null ? first : first + bits.nextClearBit(index) - index;
                if (next <= end) {
                    if (skip > 0) {
                        skip--;
                        first = next + 1;
                        continue;
                    }
                    if (advance) cursor = start + (row - top) * tile + next - left + 1;
                    return new ChunkPos(next, row);
                }
                first = end + 1;
            }
        }
        if (advance) cursor = start + area;
        return null;
    }

    private int origin(int coordinate) {
        // Align preview tiles to 4-chunk boundaries (using floor masking) so all 16 chunks stay grouped even at
        // negative coordinates.
        return tile == PREVIEW_TILE ? coordinate & -PREVIEW_TILE : coordinate - tile / 2;
    }

    public boolean contains(ChunkPos pos) {
        return pos.distanceSquared(x, z) <= (long) radius * radius;
    }

    public void upcoming(int through, int limit, Consumer<ChunkPos> request) {
        if (changes.isEmpty()) return;
        for (var entry : changes.entrySet()) {
            if (limit-- <= 0) return;
            var revision = entry.getValue();
            if (through - revision.readyAt() < 0) {
                if (revision.delayed()) continue;
                return;
            }
            var pos = entry.getKey();
            if (contains(pos) && seen(pos)) request.accept(pos);
        }
    }

    public ChunkPos next(int tick, Predicate<ChunkPos> watched) {
        if (!changes.isEmpty()) {
            var iterator = changes.entrySet()
                .iterator();
            while (iterator.hasNext()) {
                var entry = iterator.next();
                var revision = entry.getValue();
                if (tick - revision.readyAt() < 0) {
                    // Skip delayed retries that are not ready yet so they do not block normal refresh entries queued
                    // behind them.
                    if (revision.delayed()) continue;
                    break;
                }
                var pos = entry.getKey();
                // Keep the refresh entry until a new terrain frame is actually queued, including when shared with
                // another player.
                if (contains(pos) && seen(pos) && !watched.test(pos)) return pos;
                iterator.remove();
                if (revision.initial() && !contains(pos)) forget(pos);
            }
        }
        for (int i = 0; i < SCAN_BUDGET && (!priority.isEmpty() || cursor < total); i++) {
            ChunkPos pos;
            if (priority.isEmpty()) {
                pos = candidate(true, 0);
                if (pos == null) continue;
            } else {
                pos = priority.removeFirst();
                if (!pos.valid() || !contains(pos) || seen(pos)) continue;
            }
            if (!watched.test(pos)) return pos;
            mark(pos);
        }
        return null;
    }

    /**
     * Marks an already-scanned chunk as needing a refresh after nearby population activity.
     * Unseen chunks are ignored so population callbacks do not trigger extra generation requests.
     */
    public void changed(ChunkPos pos, int readyAt) {
        if (changes.size() < CHANGE_LIMIT && contains(pos) && seen(pos))
            changes.putIfAbsent(pos, new Revision(readyAt, false, 0));
    }

    /**
     * Reserves a newly generated chunk and delays its initial read until neighboring chunks have had a chance to
     * populate it.
     */
    public boolean defer(ChunkPos pos, int readyAt) {
        if (changes.size() >= CHANGE_LIMIT || !contains(pos) || seen(pos)) return false;
        mark(pos);
        changes.put(pos, new Revision(readyAt, true, 0));
        return true;
    }

    /**
     * Records a failed terrain read and returns true when the caller should log the failure.
     * Deferred initial reads retry with backoff instead of triggering chunk generation again.
     */
    public boolean readFailed(ChunkPos pos, int readyAt) {
        var revision = changes.get(pos);
        if (revision == null || !revision.initial()) {
            mark(pos);
            return true;
        }
        int retries = Math.min(MAX_READ_RETRIES + 1, revision.retries() + 1);
        boolean delayed = retries > MAX_READ_RETRIES;
        // Re-insert the coordinate at the tail of the bounded queue; after exhausting fast retries, report once and
        // switch to a longer backoff.
        changes.remove(pos);
        changes.put(pos, new Revision(delayed ? readyAt + READ_BACKOFF : readyAt, true, retries));
        return delayed && !revision.delayed();
    }

    public boolean awaitingInitial(ChunkPos pos) {
        var revision = changes.get(pos);
        return revision != null && revision.initial();
    }

    public boolean needsRefresh(ChunkPos pos) {
        return changes.containsKey(pos);
    }

    public void refresh(ChunkPos pos) {
        if (!contains(pos)) return;
        forget(pos);
        if (priority.add(pos) && priority.size() > PRIORITY_LIMIT) {
            priority.removeFirst();
            cursor = 0;
        }
    }

    public void forget(ChunkPos pos) {
        changes.remove(pos);
        var bits = visited.get(region(pos.x(), pos.z()));
        if (bits != null) bits.clear(slot(pos.x(), pos.z()));
    }

    public void mark(ChunkPos pos) {
        changes.remove(pos);
        priority.remove(pos);
        visited.computeIfAbsent(region(pos.x(), pos.z()), k -> new BitSet(1024))
            .set(slot(pos.x(), pos.z()));
    }

    public boolean seen(ChunkPos pos) {
        var bits = visited.get(region(pos.x(), pos.z()));
        return bits != null && bits.get(slot(pos.x(), pos.z()));
    }

    private static long region(int x, int z) {
        return ChunkPos.key(x >> 5, z >> 5);
    }

    private static int slot(int x, int z) {
        return (z & 31) << 5 | (x & 31);
    }
}
