package dev.chunker.task;

import java.io.IOException;
import java.nio.file.Files;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;

import dev.chunker.area.ChunkPos;
import dev.chunker.area.Selection;
import dev.chunker.area.Selection.Footprint;
import dev.chunker.area.Traversal;
import dev.chunker.storage.CoordinateFile;
import dev.chunker.storage.TaskStore;
import dev.chunker.storage.TaskStore.Checkpoint;

public class GenerationTask implements AutoCloseable {

    public enum State {
        PREPARING,
        RUNNING,
        PAUSED,
        COMPLETE,
        CANCELLED
    }

    public record Progress(UUID id, Selection selection, State state, long next, long total, long completed,
        long elapsedMillis, double rate, long etaSeconds, ChunkPos last) {}

    private final UUID id;
    private final TaskStore store;
    private final Footprint area;
    private final Supplier<Future<?>> scan;
    private Future<?> preparing;
    private Selection selection;
    private Traversal traversal;
    private State state;
    private long next;
    private long completed;
    private long elapsed;
    private long started;
    private long lastSave;
    private long lastReport;
    private long nextAllowed;
    private long sampleTime;
    private long sampleCount;
    private long sampleCompleted;
    private double rate;
    private double positionRate;
    private ChunkPos last;

    public GenerationTask(TaskStore store, Checkpoint checkpoint, Supplier<Future<?>> scan) throws IOException {
        this.store = store;
        this.id = checkpoint.id();
        this.selection = checkpoint.selection();
        this.area = selection.footprint();
        this.next = checkpoint.next();
        this.completed = checkpoint.completed();
        this.elapsed = checkpoint.elapsedMillis();
        this.scan = scan;
        if (scan == null || Files.isRegularFile(store.coordinates(id))) open();
        if (checkpoint.paused()) state = State.PAUSED;
        else resume();
    }

    private void open() throws IOException {
        var source = Traversal.fileBased(selection.pattern()) ? new CoordinateFile(store.coordinates(id))
            : Traversal.of(selection);
        if (next > source.size()) {
            source.close();
            throw new IOException("Checkpoint beyond end of traversal");
        }
        traversal = source;
    }

    private boolean prepare() throws IOException, ExecutionException, InterruptedException {
        var path = store.coordinates(id);
        if (preparing == null && !Files.isRegularFile(path)) {
            // Refuse to regenerate the coordinate snapshot once progress has started, because a new scan could produce
            // coordinates in a different order.
            if (next != 0) throw new IOException("Missing coordinate snapshot " + path);
            preparing = scan.get();
        }
        if (preparing != null) {
            if (!preparing.isDone()) return false;
            try {
                preparing.get();
            } finally {
                // Clear the preparation future so a failed input can be fixed and retried with /chunker continue.
                preparing = null;
            }
        }
        open();
        state = State.RUNNING;
        return true;
    }

    public int dimension() {
        return selection.dimension();
    }

    public State state() {
        return state;
    }

    public boolean active() {
        return state == State.RUNNING || state == State.PREPARING;
    }

    public void resume() {
        state = traversal == null ? State.PREPARING : State.RUNNING;
        started = lastSave = lastReport = sampleTime = nextAllowed = System.nanoTime();
        sampleCount = next;
        sampleCompleted = completed;
        rate = positionRate = 0;
    }

    public void pause() {
        if (!active()) return;
        elapsed = elapsedMillis();
        state = State.PAUSED;
        stopScan();
    }

    public void limit(int limit) {
        selection = selection.limit(limit);
        nextAllowed = System.nanoTime();
    }

    /**
     * Returns the chunk that will be targeted immediately after the current one, or null if unavailable.
     * While a step is in progress, {@code next} still points to the current target until population succeeds.
     */
    public ChunkPos following() {
        return following(1);
    }

    public ChunkPos following(int distance) {
        if (distance < 1 || state != State.RUNNING
            || selection.limit() != 0
            || !(traversal instanceof Traversal.Indexed indexed)
            || distance >= indexed.size() - next) return null;
        var pos = indexed.at(next + distance);
        return selected(pos) ? pos : null;
    }

    public void lookAhead(int count, Consumer<ChunkPos> request) {
        if (state != State.RUNNING || selection.limit() > 0 && selection.limit() < 20) return;
        long end = Math.min(traversal.size(), next + count);
        for (long index = next; index < end; index++) {
            ChunkPos pos;
            try {
                pos = traversal.at(index);
            } catch (IOException unavailable) {
                // Ignore read errors during look-ahead; only the ordered step should fail the task or advance the
                // checkpoint.
                return;
            }
            if (selected(pos)) request.accept(pos);
        }
    }

    private boolean selected(ChunkPos pos) {
        return pos.valid() && (selection.pattern()
            .startsWith("csv:") || area.contains(pos.x(), pos.z()));
    }

    /**
     * Processes the next selected chunk and advances the checkpoint only after population succeeds.
     * Limits the number of out-of-bounds chunks skipped per call so scheduling remains fair across tasks.
     */
    public boolean step(Consumer<ChunkPos> generator) throws IOException, ExecutionException, InterruptedException {
        if (state == State.PREPARING && !prepare()) return false;
        long now = System.nanoTime();
        if (state != State.RUNNING || now - nextAllowed < 0) return false;
        long previous = next;
        for (int skipped = 0; skipped < 256 && next < traversal.size(); skipped++) {
            var pos = traversal.at(next);
            if (!selected(pos)) {
                next++;
                continue;
            }
            generator.accept(pos);
            next++;
            completed++;
            last = pos;
            if (selection.limit() > 0) {
                // Carry up to one server tick (50 ms) of timing credit; resetting to now after every chunk would cap
                // fast tasks at 20 chunks per second.
                long period = Math.max(1, 1_000_000_000L / selection.limit());
                nextAllowed = now - Math.min(now - nextAllowed, 50_000_000L) + period;
            }
            break;
        }
        now = System.nanoTime();
        long interval = now - sampleTime;
        if (interval >= 1_000_000_000L) {
            double scale = 1_000_000_000d / interval;
            double weight = positionRate == 0 ? 1 : 0.3;
            rate += ((completed - sampleCompleted) * scale - rate) * weight;
            positionRate += ((next - sampleCount) * scale - positionRate) * weight;
            sampleTime = now;
            sampleCount = next;
            sampleCompleted = completed;
        }
        if (next == traversal.size()) {
            elapsed = elapsedMillis();
            state = State.COMPLETE;
        }
        return next != previous;
    }

    public boolean reportDue(int seconds) {
        long now = System.nanoTime();
        if (!active() || now - lastReport < TimeUnit.SECONDS.toNanos(seconds)) return false;
        lastReport = now;
        return true;
    }

    public void saveIfDue() throws IOException {
        if (active() && System.nanoTime() - lastSave >= TimeUnit.SECONDS.toNanos(30)) save();
    }

    private long elapsedMillis() {
        return elapsed + (active() ? TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) : 0);
    }

    public Progress progress() {
        long total = traversal == null ? 0 : traversal.size();
        long millis = elapsedMillis();
        if (state == State.PAUSED || state == State.CANCELLED)
            return new Progress(id, selection, state, next, total, completed, millis, 0, -1, last);
        double perSecond = millis == 0 ? 0 : 1000d / millis;
        double current = positionRate > 0 && state != State.COMPLETE ? rate : completed * perSecond;
        double positions = positionRate > 0 ? positionRate : next * perSecond;
        long eta = state == State.COMPLETE ? 0
            : positions == 0 || total == 0 ? -1 : (long) Math.ceil((total - next) / positions);
        return new Progress(id, selection, state, next, total, completed, millis, current, eta, last);
    }

    private Checkpoint checkpoint() {
        return new Checkpoint(id, selection, next, completed, elapsedMillis(), !active());
    }

    public void save() throws IOException {
        store.save(checkpoint());
        lastSave = System.nanoTime();
    }

    public void discard() throws IOException {
        var outcome = state == State.COMPLETE ? State.COMPLETE : State.CANCELLED;
        pause();
        try {
            close();
            store.remove(checkpoint());
        } catch (IOException error) {
            // Clear the traversal so a retry reopens the coordinate snapshot, since Windows requires closing the file
            // before deleting it.
            if (scan != null) traversal = null;
            state = State.PAUSED;
            throw error;
        }
        state = outcome;
    }

    private void stopScan() {
        if (preparing != null) {
            preparing.cancel(true);
            preparing = null;
        }
    }

    @Override
    public void close() throws IOException {
        stopScan();
        if (traversal != null) traversal.close();
    }
}
