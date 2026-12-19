package dev.chunker.network;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

import dev.chunker.area.Selection;
import dev.chunker.config.Settings.Mode;
import dev.chunker.task.GenerationTask.Progress;
import dev.chunker.task.GenerationTask.State;

public class PanelProtocol {

    public static final String CHANNEL = "chunker:panel";
    public static final int MAX_BYTES = 512;
    private static final int VERSION = 1;

    private PanelProtocol() {}

    public enum Action {
        STATUS,
        START,
        PAUSE,
        RESUME,
        CANCEL,
        CONFIRM,
        LIMIT,
        PREVIEW,
        REAL,
        OFF,
        RADIUS,
        DISMISS
    }

    public enum Result {
        OK,
        UPDATED,
        STARTED,
        EXISTS,
        CONFIRM,
        CHANGED,
        INVALID,
        FAILED,
        DENIED
    }

    public record Request(int serial, int dimension, Action action, UUID token, int value, Selection selection) {

        public Request {
            if (action == null) throw new IllegalArgumentException("Missing panel action");
            if (action == Action.START && (selection == null || selection.dimension() != dimension))
                throw new IllegalArgumentException("Invalid panel selection");
            boolean needsToken = switch (action) {
                case PAUSE, RESUME, CANCEL, CONFIRM, LIMIT, DISMISS -> true;
                default -> false;
            };
            if (needsToken && token == null) throw new IllegalArgumentException("Missing panel token");
        }

        public byte[] encode() {
            var data = header(serial, dimension);
            data.put((byte) action.ordinal());
            switch (action) {
                case START -> writeSelection(data, selection);
                case PAUSE, RESUME, CANCEL, CONFIRM, DISMISS -> writeId(data, token);
                case LIMIT -> {
                    writeId(data, token);
                    data.putInt(value);
                }
                case RADIUS -> data.putInt(value);
                default -> {}
            }
            return bytes(data);
        }

        public static Request decode(byte[] bytes) {
            var data = payload(bytes);
            int serial = data.getInt(), dimension = data.getInt();
            var action = enumValue(Action.values(), data.get());
            UUID token = null;
            int value = 0;
            Selection selection = null;
            switch (action) {
                case START -> selection = readSelection(data, dimension);
                case PAUSE, RESUME, CANCEL, CONFIRM, DISMISS -> token = readId(data);
                case LIMIT -> {
                    token = readId(data);
                    value = data.getInt();
                }
                case RADIUS -> value = data.getInt();
                default -> {}
            }
            if (data.hasRemaining()) throw new IllegalArgumentException("Invalid action length");
            return new Request(serial, dimension, action, token, value, selection);
        }
    }

    public record Job(UUID id, Selection selection, State state, long next, long total, long completed, double rate,
        long eta) {

        public static Job from(Progress progress) {
            return new Job(
                progress.id(),
                progress.selection(),
                progress.state(),
                progress.next(),
                progress.total(),
                progress.completed(),
                progress.rate(),
                progress.etaSeconds());
        }

        private void write(ByteBuffer data) {
            writeId(data, id);
            writeSelection(data, selection);
            data.put((byte) state.ordinal())
                .putLong(next)
                .putLong(total)
                .putLong(completed)
                .putDouble(rate)
                .putLong(eta);
        }

        private static Job read(ByteBuffer data, int dimension) {
            return new Job(
                readId(data),
                readSelection(data, dimension),
                enumValue(State.values(), data.get()),
                data.getLong(),
                data.getLong(),
                data.getLong(),
                data.getDouble(),
                data.getLong());
        }
    }

    public record View(int serial, int dimension, Result result, UUID confirmation, boolean operator, Mode mode,
        int radius, double mspt, long previews, long generated, Job job) {

        public byte[] encode() {
            var data = header(serial, dimension);
            data.put((byte) result.ordinal());
            if (result == Result.CONFIRM) writeId(data, confirmation);
            data.put((byte) (operator ? 1 : 0))
                .put((byte) mode.ordinal())
                .putInt(radius);
            if (operator) {
                data.putDouble(mspt)
                    .putLong(previews)
                    .putLong(generated);
                if (job != null) job.write(data);
            }
            return bytes(data);
        }

        public static View decode(byte[] bytes) {
            var data = payload(bytes);
            int serial = data.getInt(), dimension = data.getInt();
            var result = enumValue(Result.values(), data.get());
            UUID confirmation = result == Result.CONFIRM ? readId(data) : null;
            boolean operator = data.get() != 0;
            Mode mode = enumValue(Mode.values(), data.get());
            int radius = data.getInt();
            double mspt = operator ? data.getDouble() : 0;
            long previews = operator ? data.getLong() : 0;
            long generated = operator ? data.getLong() : 0;
            var job = operator && data.hasRemaining() ? Job.read(data, dimension) : null;
            if (data.hasRemaining()) throw new IllegalArgumentException("Invalid panel response length");
            return new View(
                serial,
                dimension,
                result,
                confirmation,
                operator,
                mode,
                radius,
                mspt,
                previews,
                generated,
                job);
        }
    }

    private static <T extends Enum<T>> T enumValue(T[] values, byte ordinal) {
        if (ordinal < 0 || ordinal >= values.length) throw new IllegalArgumentException("Invalid enum ordinal");
        return values[ordinal];
    }

    private static ByteBuffer header(int serial, int dimension) {
        return ByteBuffer.allocate(MAX_BYTES)
            .put((byte) VERSION)
            .putInt(serial)
            .putInt(dimension);
    }

    private static byte[] bytes(ByteBuffer data) {
        byte[] bytes = new byte[data.position()];
        data.flip();
        data.get(bytes);
        return bytes;
    }

    private static ByteBuffer payload(byte[] bytes) {
        var data = ByteBuffer.wrap(bytes);
        if (bytes.length > MAX_BYTES || data.get() != VERSION)
            throw new IllegalArgumentException("Unsupported panel version");
        return data;
    }

    private static void writeId(ByteBuffer data, UUID id) {
        data.putLong(id.getMostSignificantBits())
            .putLong(id.getLeastSignificantBits());
    }

    private static UUID readId(ByteBuffer data) {
        return new UUID(data.getLong(), data.getLong());
    }

    private static void writeSelection(ByteBuffer data, Selection area) {
        data.putDouble(area.centerX())
            .putDouble(area.centerZ())
            .putDouble(area.radiusX())
            .putDouble(area.radiusZ())
            .putInt(area.limit());
        writeString(data, area.shape());
        writeString(data, area.pattern());
    }

    private static Selection readSelection(ByteBuffer data, int dimension) {
        double x = data.getDouble(), z = data.getDouble(), rx = data.getDouble(), rz = data.getDouble();
        int limit = data.getInt();
        return new Selection(dimension, readString(data), x, z, rx, rz, readString(data), limit);
    }

    private static void writeString(ByteBuffer data, String text) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > 127) throw new IllegalArgumentException("Panel name too long");
        data.put((byte) bytes.length)
            .put(bytes);
    }

    private static String readString(ByteBuffer data) {
        int length = data.get();
        if (length < 0 || length > data.remaining()) throw new IllegalArgumentException("Invalid panel name");
        byte[] name = new byte[length];
        data.get(name);
        return new String(name, StandardCharsets.UTF_8);
    }
}
