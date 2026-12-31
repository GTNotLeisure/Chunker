package dev.chunker.worldgen;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

import dev.chunker.Chunker;
import dev.chunker.api.worldgen.ChunkPyramid;
import dev.chunker.api.worldgen.ChunkStatus;
import dev.chunker.api.worldgen.GenerationStep;
import dev.chunker.api.worldgen.GenerationWorld;
import dev.chunker.api.worldgen.WorldGenRegion;
import dev.chunker.area.ChunkPos;

/**
 * One world and one generator configuration. Only the server manages claims. Workers receive
 * immutable coordinates and the futures of strictly earlier stages, never a world or a provider.
 */
public class GenerationGraph implements AutoCloseable {

    private static final int MAX_NODES = 8192;
    // A FULL request spans 23 columns in the widest input. Retain a direct slot for each
    // nearby coordinate. Distant positions may alias and still resolve through the owning map.
    private static final int WIDTH = 32;
    private static final int MASK = WIDTH - 1;

    private record Key(GenerationStep<?> step, ChunkPos position) {}

    private static class Claims {

        private final Map<GenerationStep<?>, Node> roots = new IdentityHashMap<>(4);
        private boolean needsTerrain;
    }

    private static class Node implements WorldGenRegion {

        private final Key key;
        private final GenerationWorld world;
        private final Node[][] dependencies;
        private CompletableFuture<?> future;
        private volatile boolean retired;
        private int references = 1;
        private final AtomicBoolean publication;

        private Node(Key key, GenerationWorld world, AtomicBoolean publication) {
            this.publication = publication;
            this.key = key;
            this.world = world;
            dependencies = new Node[key.step()
                .inputs()
                .size()][];
        }

        @Override
        public boolean cancelled() {
            return retired || publication != null && !publication.get();
        }

        @Override
        public GenerationWorld world() {
            return world;
        }

        @Override
        public ChunkPyramid pyramid() {
            return key.step()
                .pyramid();
        }

        @Override
        public ChunkStatus status() {
            return key.step()
                .status();
        }

        @Override
        public int chunkX() {
            return key.position()
                .x();
        }

        @Override
        public int chunkZ() {
            return key.position()
                .z();
        }

        @Override
        public <T> T get(GenerationStep<T> input, int x, int z) {
            var inputs = key.step()
                .inputs();
            for (int i = 0; i < inputs.size(); i++) {
                var declared = inputs.get(i);
                if (declared.step() != input) continue;
                int radius = declared.radius();
                long dx = (long) x - chunkX(), dz = (long) z - chunkZ();
                if (Math.abs(dx) > radius || Math.abs(dz) > radius)
                    throw new IndexOutOfBoundsException("Outside " + input.id() + " at " + x + ", " + z);
                var node = dependencies[i][((int) dz + radius) * (radius * 2 + 1) + (int) dx + radius];
                return node.result(input);
            }
            throw new IllegalArgumentException("Undeclared input " + input.id());
        }

        // The identity comparison links the erased future to its registered result type.
        @SuppressWarnings("unchecked")
        private <T> T result(GenerationStep<T> step) {
            if (step != key.step()) throw new IllegalArgumentException(step.id());
            return (T) future.getNow(null);
        }

        private void submit(List<CompletableFuture<?>> waiting, Executor executor, Set<GenerationStep<?>> failed,
            Function<WorldGenRegion, ?> task) {
            if (waiting.isEmpty()) {
                future = CompletableFuture.supplyAsync(() -> compute(failed, task), executor);
                return;
            }
            var ready = switch (waiting.size()) {
                case 1 -> waiting.getFirst();
                default -> CompletableFuture.allOf(waiting.toArray(CompletableFuture<?>[]::new));
            };
            future = ready.thenApplyAsync(ignored -> compute(failed, task), executor);
        }

        private Object compute(Set<GenerationStep<?>> failed, Function<WorldGenRegion, ?> task) {
            var step = key.step();
            if (cancelled()) return null;
            if (failed.contains(step)) throw new IllegalStateException("Disabled step " + step.id());
            try {
                return task == null ? step.prepare(this) : task.apply(this);
            } catch (RuntimeException | LinkageError error) {
                if (!cancelled() && failed.add(step))
                    Chunker.LOG.warn("Disabling generation step {} for this world", step.id(), error);
                throw error;
            }
        }
    }

    private final Thread owner = Thread.currentThread();
    private final GenerationWorld world;
    private final Executor workers;
    private final List<GenerationStep<?>> steps = new ArrayList<>();
    private final List<GenerationStep<?>> loadingSteps = new ArrayList<>();
    private final List<GenerationStep<?>> loadingSnapshots = new ArrayList<>();
    private final Map<ChunkPos, Claims> restorations = new LinkedHashMap<>();
    private final Map<GenerationStep<?>, LinkedHashMap<ChunkPos, Node>> snapshots = new IdentityHashMap<>();
    // Never attach owner-side validators to a node reachable from the worker executor.
    private final Map<Node, BooleanSupplier> validators = new IdentityHashMap<>();
    private final Map<Key, Node> nodes = new HashMap<>();
    private final Map<ChunkPos, Claims> claims = new HashMap<>();
    private final Map<GenerationStep<?>, Node[]> neighborhoods = new IdentityHashMap<>();
    private final Set<GenerationStep<?>> failed = ConcurrentHashMap.newKeySet();
    private final boolean providerOnly;
    private boolean closed;

    public GenerationGraph(GenerationWorld world, List<GenerationStep<?>> registered, Executor workers) {
        this.world = world;
        this.workers = workers;
        var enabled = new HashSet<GenerationStep<?>>();
        for (var step : registered) {
            try {
                if (step.inputs()
                    .stream()
                    .allMatch(input -> enabled.contains(input.step())) && step.enabled(world)) {
                    enabled.add(step);
                    boolean restoring = step.pyramid() == ChunkPyramid.LOADING;
                    if (step.requiresSnapshot()) {
                        snapshots.put(step, new LinkedHashMap<>());
                        if (restoring) loadingSnapshots.add(step);
                    } else if (restoring) loadingSteps.add(step);
                    else steps.add(step);
                    for (var input : step.inputs()) {
                        neighborhoods.computeIfAbsent(input.step(), ignored -> new Node[WIDTH * WIDTH]);
                    }
                }
            } catch (RuntimeException | LinkageError error) {
                Chunker.LOG.warn("Skipping generation step {} for this world", step.id(), error);
            }
        }
        providerOnly = steps.stream()
            .allMatch(GenerationStep::providerOnly);
    }

    public void schedule(GenerationWindow window) {
        var terrain = window.terrain();
        schedule(providerOnly ? terrain : window.requested(), terrain);
    }

    public void schedule(List<ChunkPos> required) {
        schedule(required, required);
    }

    private void schedule(List<ChunkPos> required, List<ChunkPos> terrain) {
        checkOwner();
        if (closed || steps.isEmpty()) return;
        var previous = claims.entrySet()
            .iterator();
        while (previous.hasNext()) {
            var entry = previous.next();
            if (required.contains(entry.getKey())) continue;
            release(entry.getValue());
            previous.remove();
        }
        for (var pos : required) {
            if (!pos.valid()) continue;
            var group = claims.get(pos);
            boolean missing = required == terrain || terrain.contains(pos);
            boolean fresh = group == null;
            if (fresh) {
                group = new Claims();
                claims.put(pos, group);
            } else if (missing == group.needsTerrain) continue;
            // A retained population request can lose or regain a loaded corner between ticks.
            // Only provider roots change. Consumed decoration claims must never be reissued.
            group.needsTerrain = missing;
            for (var step : steps) {
                if (step.providerOnly()) {
                    if (!missing) {
                        var old = group.roots.remove(step);
                        if (old != null) release(old);
                        continue;
                    }
                } else if (!fresh) continue;
                var node = acquire(new Key(step, pos));
                if (node != null) group.roots.put(step, node);
            }
        }
    }

    // Only a real provider load has an activation claim. A disk hint or a metadata-only
    // rescan must not cause load callbacks or advertise a neighboring chunk as restored.
    public boolean restore(ChunkPos position) {
        checkOwner();
        if (closed || !position.valid() || loadingSteps.isEmpty() && loadingSnapshots.isEmpty()) return false;
        var previous = restorations.remove(position);
        if (previous != null) release(previous);
        for (var step : loadingSnapshots) {
            var old = snapshots.get(step)
                .remove(position);
            if (old != null) release(old);
        }
        if (restorations.size() >= GenerationStep.Snapshot.MAX_PENDING) {
            var oldest = restorations.values()
                .iterator();
            release(oldest.next());
            oldest.remove();
        }
        var group = new Claims();
        restorations.put(position, group);
        for (var step : loadingSteps) {
            var node = acquire(new Key(step, position));
            if (node != null) group.roots.put(step, node);
        }
        return true;
    }

    /** Drop activation claims at the end of the physical request. Explicit snapshots retain their own inputs. */
    public void endRestores() {
        checkOwner();
        if (restorations.isEmpty()) return;
        for (var group : restorations.values()) release(group);
        restorations.clear();
    }

    private void release(Claims group) {
        for (var node : group.roots.values()) release(node);
    }

    private Claims claimsFor(GenerationStep<?> step, ChunkPos pos) {
        return (step.pyramid() == ChunkPyramid.LOADING ? restorations : claims).get(pos);
    }

    private static int slot(int x, int z) {
        return (z & MASK) * WIDTH + (x & MASK);
    }

    private Node neighbor(GenerationStep<?> step, Node[] grid, int x, int z) {
        int index = slot(x, z);
        var cached = grid[index];
        if (cached != null && cached.chunkX() == x && cached.chunkZ() == z) {
            if (failed.contains(step)) return null;
            cached.references++;
            return cached;
        }
        var node = acquire(new Key(step, new ChunkPos(x, z)));
        grid[index] = node;
        return node;
    }

    public boolean accepts(GenerationStep<?> step) {
        checkOwner();
        return !closed && snapshots.containsKey(step) && !failed.contains(step);
    }

    public void cancel(GenerationStep<?> step, ChunkPos position) {
        checkOwner();
        var pending = snapshots.get(step);
        if (pending == null) return;
        var old = pending.remove(position);
        if (old != null) release(old);
    }

    /** Explicit roots have a separate claim lifetime. Their dependencies share the ordinary graph. */
    public <T> boolean submit(GenerationStep<T> step, ChunkPos position, Function<WorldGenRegion, T> task) {
        return submit(step, position, task, null);
    }

    public <T> boolean submit(GenerationStep<T> step, ChunkPos position, Function<WorldGenRegion, T> task,
        AtomicBoolean publication) {
        return submit(step, position, task, publication, null);
    }

    public <T> boolean submit(GenerationStep<T> step, ChunkPos position, Function<WorldGenRegion, T> task,
        AtomicBoolean publication, BooleanSupplier validator) {
        checkOwner();
        var pending = snapshots.get(step);
        if (closed || pending == null || !position.valid() || task == null) return false;
        if (step.pyramid() == ChunkPyramid.LOADING && !restorations.containsKey(position)) return false;
        var previous = pending.remove(position);
        if (previous != null) release(previous);
        if (failed.contains(step)) return false;
        if (pending.size() >= GenerationStep.Snapshot.MAX_PENDING) {
            var oldest = pending.values()
                .iterator();
            var victim = oldest.next();
            oldest.remove();
            release(victim);
        }
        var node = acquire(new Key(step, position), task, publication);
        if (node == null) return false;
        if (node.future.isCompletedExceptionally()) {
            release(node);
            return false;
        }
        pending.put(position, node);
        if (validator != null) validators.put(node, validator);
        return true;
    }

    private Node acquire(Key key) {
        return acquire(key, null, null);
    }

    private Node acquire(Key key, Function<WorldGenRegion, ?> task, AtomicBoolean publication) {
        if (!key.position()
            .valid() || failed.contains(key.step())) return null;
        var shared = nodes.get(key);
        if (shared != null) {
            shared.references++;
            return shared;
        }
        if (nodes.size() >= MAX_NODES) return null;

        var node = new Node(key, world, publication);
        nodes.put(key, node);
        List<CompletableFuture<?>> waiting = node.dependencies.length == 0 ? List.of() : new ArrayList<>();
        int index = 0;
        for (var input : key.step()
            .inputs()) {
            int radius = input.radius(), width = 2 * radius + 1;
            var square = new Node[width * width];
            node.dependencies[index++] = square;
            int slot = 0;
            var grid = neighborhoods.get(input.step());
            for (int dz = -radius; dz <= radius; dz++) {
                for (int dx = -radius; dx <= radius; dx++) {
                    var other = neighbor(input.step(), grid, node.chunkX() + dx, node.chunkZ() + dz);
                    if (other == null) {
                        release(node);
                        return null;
                    }
                    square[slot++] = other;
                    // Shared rings are normally complete. Only unfinished or failed inputs
                    // need a barrier. A completed future remains available through the retained node.
                    if (!other.future.isDone() || other.future.isCompletedExceptionally()) waiting.add(other.future);
                }
            }
        }
        try {
            node.submit(waiting, workers, failed, task);
            return node;
        } catch (RejectedExecutionException saturated) {
            release(node);
            return null;
        }
    }

    private void release(Node node) {
        if (--node.references != 0) return;
        node.retired = true;
        if (!validators.isEmpty()) validators.remove(node);
        nodes.remove(node.key);
        var grid = neighborhoods.get(node.key.step());
        if (grid != null) {
            int index = slot(node.chunkX(), node.chunkZ());
            if (grid[index] == node) grid[index] = null;
        }
        for (var square : node.dependencies) {
            if (square == null) break;
            for (var child : square) {
                if (child == null) break;
                release(child);
            }
        }
    }

    public boolean scheduled(GenerationStep<?> step, ChunkPos pos) {
        checkOwner();
        if (step.requiresSnapshot()) {
            var pending = snapshots.get(step);
            var node = pending == null ? null : pending.get(pos);
            return node != null && !node.cancelled() && !failed.contains(step);
        }
        var group = claimsFor(step, pos);
        return group != null && group.roots.containsKey(step) && !failed.contains(step);
    }

    public <T> Optional<T> take(GenerationStep<T> step, int x, int z) {
        return take(step, x, z, null);
    }

    public <T> Optional<T> take(GenerationStep<T> step, int x, int z, AtomicBoolean publication) {
        checkOwner();
        var pos = new ChunkPos(x, z);
        Node node;
        if (step.requiresSnapshot()) {
            var pending = snapshots.get(step);
            node = pending == null ? null : pending.get(pos);
            // A wrong caller must not consume or retire the matching live chunk's claim.
            if (node == null || node.publication != publication) return Optional.empty();
            pending.remove(pos);
        } else {
            var group = claimsFor(step, pos);
            node = group == null ? null : group.roots.remove(step);
        }
        if (node == null) return Optional.empty();
        try {
            if (closed || node.cancelled()
                || failed.contains(step)
                || !node.future.isDone()
                || node.future.isCompletedExceptionally()) return Optional.empty();
            var validator = validators.isEmpty() ? null : validators.get(node);
            if (validator != null && !validator.getAsBoolean()) return Optional.empty();
            return Optional.of(node.result(step));
        } finally {
            release(node);
        }
    }

    private void checkOwner() {
        if (Thread.currentThread() != owner) throw new IllegalStateException("Wrong generation graph owner");
    }

    @Override
    public void close() {
        checkOwner();
        closed = true;
        for (var node : nodes.values()) node.retired = true;
        claims.clear();
        restorations.clear();
        snapshots.clear();
        validators.clear();
        nodes.clear();
        neighborhoods.clear();
    }
}
