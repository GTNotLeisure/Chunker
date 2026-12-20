package dev.chunker.storage;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Properties;
import java.util.UUID;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import dev.chunker.area.Selection;

public class TaskStore {

    private static final Logger LOG = LogManager.getLogger("Chunker");
    private final Path directory;

    public TaskStore(Path world) throws IOException {
        directory = Files.createDirectories(world.resolve("chunker/tasks"));
    }

    public record Checkpoint(UUID id, Selection selection, long next, long completed, long elapsedMillis,
        boolean paused) {

        public Checkpoint {
            if (next < 0 || completed < 0 || completed > next || elapsedMillis < 0)
                throw new IllegalArgumentException("Invalid checkpoint");
        }
    }

    public Path coordinates(UUID id) {
        return directory.resolve(id + ".coords");
    }

    public List<Path> files() throws IOException {
        try (var files = Files.list(directory)) {
            return files.filter(
                file -> file.getFileName()
                    .toString()
                    .matches("-?[0-9]+\\.properties"))
                .filter(file -> Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS))
                .sorted()
                .toList();
        }
    }

    public Checkpoint read(Path file) throws IOException {
        var values = new Properties();
        try (var reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            values.load(reader);
        }
        var selection = new Selection(
            Integer.parseInt(values.getProperty("dimension")),
            values.getProperty("shape"),
            Double.parseDouble(values.getProperty("x")),
            Double.parseDouble(values.getProperty("z")),
            Double.parseDouble(values.getProperty("radiusX")),
            Double.parseDouble(values.getProperty("radiusZ")),
            values.getProperty("pattern"),
            Integer.parseInt(values.getProperty("limit")));
        if (!file.equals(path(selection.dimension()))) throw new IOException("Dimension mismatch in " + file);
        boolean paused = switch (values.getProperty("paused", "")) {
            case "true" -> true;
            case "false" -> false;
            default -> throw new IOException("Invalid pause state in " + file);
        };
        return new Checkpoint(
            UUID.fromString(values.getProperty("id")),
            selection,
            Long.parseLong(values.getProperty("next")),
            Long.parseLong(values.getProperty("completed")),
            Long.parseLong(values.getProperty("elapsedMillis")),
            paused);
    }

    public void save(Checkpoint checkpoint) throws IOException {
        var values = new Properties();
        var area = checkpoint.selection();
        values.setProperty(
            "id",
            checkpoint.id()
                .toString());
        values.setProperty("dimension", Integer.toString(area.dimension()));
        values.setProperty("shape", area.shape());
        values.setProperty("x", Double.toString(area.centerX()));
        values.setProperty("z", Double.toString(area.centerZ()));
        values.setProperty("radiusX", Double.toString(area.radiusX()));
        values.setProperty("radiusZ", Double.toString(area.radiusZ()));
        values.setProperty("pattern", area.pattern());
        values.setProperty("limit", Integer.toString(area.limit()));
        values.setProperty("next", Long.toString(checkpoint.next()));
        values.setProperty("completed", Long.toString(checkpoint.completed()));
        values.setProperty("elapsedMillis", Long.toString(checkpoint.elapsedMillis()));
        values.setProperty("paused", Boolean.toString(checkpoint.paused()));
        var temp = Files.createTempFile(directory, "task-", ".tmp");
        try {
            try (var writer = Files.newBufferedWriter(temp, StandardCharsets.UTF_8)) {
                values.store(writer, "Chunker 1");
            }
            Files.move(
                temp,
                path(area.dimension()),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    public boolean exists(int dimension) {
        return Files.exists(path(dimension));
    }

    public void remove(Checkpoint checkpoint) throws IOException {
        Files.deleteIfExists(
            path(
                checkpoint.selection()
                    .dimension()));
        // Delete the checkpoint first so the task cannot be resumed even if the coordinate snapshot file is locked and
        // fails to delete.
        var snapshot = coordinates(checkpoint.id());
        try {
            Files.deleteIfExists(snapshot);
        } catch (IOException error) {
            LOG.warn("Could not remove unused coordinate snapshot {}", snapshot, error);
        }
    }

    private Path path(int dimension) {
        return directory.resolve(dimension + ".properties");
    }
}
