package dev.chunker.task;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.IntFunction;
import java.util.function.IntPredicate;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import dev.chunker.area.ChunkPos;
import dev.chunker.area.Selection;
import dev.chunker.area.Traversal;
import dev.chunker.storage.CoordinateFile;
import dev.chunker.storage.TaskStore;
import dev.chunker.storage.TaskStore.Checkpoint;
import dev.chunker.task.GenerationTask.Progress;
import dev.chunker.task.GenerationTask.State;

public class GenerationService implements AutoCloseable {

    private static final Logger LOG = LogManager.getLogger("Chunker");
    private final Map<Integer, GenerationTask> jobs = new LinkedHashMap<>();
    private final List<Consumer<Progress>> listeners = new ArrayList<>();
    private final TaskStore store;
    private final Path inputs;
    private final IntFunction<Path> regions;
    private final Thread owner = Thread.currentThread();
    private final ExecutorService scanner = Executors.newSingleThreadExecutor(r -> {
        var thread = new Thread(r, "Chunker coordinate reader");
        thread.setDaemon(true);
        return thread;
    });
    private List<GenerationTask> schedule = List.of();
    private int turn;

    private void refreshSchedule() {
        schedule = List.copyOf(jobs.values());
    }

    public ChunkPos following(int dimension) {
        return following(dimension, 1);
    }

    public ChunkPos following(int dimension, int distance) {
        checkThread();
        var task = jobs.get(dimension);
        return task == null ? null : task.following(distance);
    }

    public void lookAhead(int dimension, int count, Consumer<ChunkPos> request) {
        checkThread();
        var task = jobs.get(dimension);
        if (task != null) task.lookAhead(count, request);
    }

    public GenerationService(Path world, Path inputs, IntFunction<Path> regions) throws IOException {
        this.store = new TaskStore(world);
        this.inputs = Files.createDirectories(inputs);
        this.regions = regions;
    }

    public void restore(boolean resume) throws IOException {
        checkThread();
        for (var file : store.files()) {
            try {
                var saved = store.read(file);
                if (!resume) saved = new Checkpoint(
                    saved.id(),
                    saved.selection(),
                    saved.next(),
                    saved.completed(),
                    saved.elapsedMillis(),
                    true);
                var task = build(saved);
                jobs.put(task.dimension(), task);
                refreshSchedule();
                emit(task);
            } catch (RuntimeException | IOException error) {
                LOG.error("Unable to resume {}. Checkpoint preserved.", file, error);
            }
        }
    }

    private GenerationTask build(Checkpoint saved) throws IOException {
        var selection = saved.selection();
        return new GenerationTask(store, saved, Traversal.fileBased(selection.pattern()) ? () -> scan(saved) : null);
    }

    private Future<?> scan(Checkpoint saved) {
        var selection = saved.selection();
        Path region = "world".equals(selection.pattern()) ? regions.apply(selection.dimension()) : null;
        Path snapshot = store.coordinates(saved.id());
        return scanner.submit(() -> {
            CoordinateFile.prepare(selection, inputs, region, snapshot);
            // Cancellation can race with the final atomic move; delete the snapshot only if the task checkpoint was
            // already removed, since a paused task still owns it.
            if (Thread.currentThread()
                .isInterrupted() && !store.exists(selection.dimension())) Files.deleteIfExists(snapshot);
            return null;
        });
    }

    public boolean hasTask(int dimension) {
        checkThread();
        return jobs.containsKey(dimension) || store.exists(dimension);
    }

    public boolean start(Selection selection) throws IOException {
        if (hasTask(selection.dimension())) return false;
        var task = build(new Checkpoint(UUID.randomUUID(), selection, 0, 0, 0, false));
        try {
            task.save();
        } catch (IOException e) {
            task.close();
            throw e;
        }
        jobs.put(task.dimension(), task);
        refreshSchedule();
        emit(task);
        return true;
    }

    public boolean pause(int dimension) throws IOException {
        checkThread();
        var task = jobs.get(dimension);
        if (task == null || !task.active()) return false;
        task.pause();
        try {
            task.save();
        } finally {
            emit(task);
        }
        return true;
    }

    public boolean resume(int dimension) throws IOException {
        checkThread();
        var task = jobs.get(dimension);
        if (task == null || task.state() != State.PAUSED) return false;
        task.resume();
        try {
            task.save();
        } catch (IOException error) {
            task.pause();
            throw error;
        }
        emit(task);
        return true;
    }

    public boolean cancel(int dimension) throws IOException {
        checkThread();
        var task = jobs.get(dimension);
        if (task == null) return false;
        try {
            task.discard();
        } catch (IOException error) {
            fail(task, error);
            throw error;
        }
        jobs.remove(dimension);
        refreshSchedule();
        emit(task);
        return true;
    }

    public void limit(int dimension, int value) throws IOException {
        checkThread();
        var task = jobs.get(dimension);
        if (task != null) {
            int previous = task.progress()
                .selection()
                .limit();
            task.limit(value);
            try {
                task.save();
            } catch (IOException error) {
                task.limit(previous);
                throw error;
            }
        }
    }

    public List<Progress> progress() {
        checkThread();
        return jobs.values()
            .stream()
            .map(GenerationTask::progress)
            .toList();
    }

    public void addListener(Consumer<Progress> listener) {
        checkThread();
        listeners.add(listener);
    }

    public void removeListener(Consumer<Progress> listener) {
        checkThread();
        listeners.remove(listener);
    }

    public void maintain(int updateSeconds) {
        checkThread();
        if (jobs.isEmpty()) return;
        for (var task : schedule) {
            try {
                task.saveIfDue();
                if (task.reportDue(updateSeconds)) emit(task);
            } catch (IOException error) {
                fail(task, error);
            }
        }
    }

    public boolean step(BiConsumer<Integer, ChunkPos> generator) {
        return step(ignored -> true, generator);
    }

    public boolean step(IntPredicate loaded, BiConsumer<Integer, ChunkPos> generator) {
        checkThread();
        if (jobs.isEmpty()) return false;
        var batch = schedule;
        for (int i = 0; i < batch.size(); i++) {
            if (turn >= batch.size()) turn = 0;
            var task = batch.get(turn++);
            int dim = task.dimension();
            if (!task.active() || jobs.get(dim) != task) continue;
            try {
                if (!loaded.test(dim)) continue;
                boolean advanced = task.step(pos -> generator.accept(dim, pos));
                if (task.state() == State.COMPLETE) {
                    task.discard();
                    jobs.remove(dim);
                    refreshSchedule();
                    emit(task);
                }
                if (advanced) return true;
            } catch (Exception | LinkageError error) {
                fail(task, error);
            }
        }
        return false;
    }

    private void fail(GenerationTask task, Throwable cause) {
        task.pause();
        try {
            task.save();
        } catch (IOException writeError) {
            cause.addSuppressed(writeError);
        }
        LOG.error(
            "Generation stopped in dimension " + task.dimension()
                + " at index "
                + task.progress()
                    .next(),
            cause);
        emit(task);
    }

    private void emit(GenerationTask task) {
        var progress = task.progress();
        for (var listener : List.copyOf(listeners)) {
            try {
                listener.accept(progress);
            } catch (RuntimeException error) {
                LOG.error("Progress listener failed", error);
            }
        }
    }

    private void checkThread() {
        if (Thread.currentThread() != owner || scanner.isShutdown())
            throw new IllegalStateException("Server thread required");
    }

    @Override
    public void close() {
        for (var task : jobs.values()) {
            try (task) {
                task.save();
            } catch (IOException error) {
                LOG.error("Could not save task in dimension " + task.dimension(), error);
            }
        }
        jobs.clear();
        refreshSchedule();
        listeners.clear();
        scanner.shutdownNow();
        try {
            if (!scanner.awaitTermination(5, TimeUnit.SECONDS)) LOG.warn("Coordinate reader is still stopping");
        } catch (InterruptedException error) {
            Thread.currentThread()
                .interrupt();
        }
    }
}
