package com.testpilot.workflow;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.NoSuchElementException;
import java.util.List;
import java.util.Comparator;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

@Component
public class CheckpointStore {
    private final Path directory;
    private final java.util.Set<UUID> active = ConcurrentHashMap.newKeySet();

    public CheckpointStore(@Value("${testpilot.workflow.checkpoint-dir:target/testpilot-checkpoints}") String directory) {
        this.directory = Path.of(directory).toAbsolutePath().normalize();
    }

    public RunCheckpoint load(UUID id) {
        Path file = directory.resolve(id + ".json");
        if (!Files.exists(file)) {
            throw new NoSuchElementException("运行记录不存在");
        }
        try {
            return JsonMapper.shared().readValue(Files.readString(file), RunCheckpoint.class);
        } catch (IOException error) {
            throw new IllegalStateException("无法读取运行检查点", error);
        }
    }

    public List<RecentRun> recent() {
        if (!Files.isDirectory(directory)) {
            return List.of();
        }
        try (var files = Files.list(directory)) {
            return files.filter(path -> path.getFileName().toString().matches("[a-f0-9-]{36}\\.json"))
                    .sorted(Comparator.comparingLong(CheckpointStore::modified).reversed())
                    .limit(50)
                    .map(path -> {
                        String filename = path.getFileName().toString();
                        var run = load(UUID.fromString(filename.substring(0, 36)));
                        return new RecentRun(run.runId(), run.taskName(), run.status(), run.evaluation(), modified(path));
                    }).toList();
        } catch (IOException error) {
            throw new IllegalStateException("无法读取历史运行", error);
        }
    }

    private static long modified(Path path) {
        try {
            return Files.getLastModifiedTime(path).toMillis();
        } catch (IOException error) {
            return 0;
        }
    }

    public record RecentRun(UUID runId, String taskName, RunCheckpoint.Status status,
                            RunEvaluation evaluation, long updatedAt) {}

    public void save(RunCheckpoint checkpoint) {
        try {
            Files.createDirectories(directory);
            Path temporary = Files.createTempFile(directory, checkpoint.runId() + "-", ".tmp");
            try {
                Files.writeString(temporary, JsonMapper.shared().writeValueAsString(checkpoint));
                Files.move(temporary, directory.resolve(checkpoint.runId() + ".json"),
                        StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(temporary);
            }
        } catch (IOException error) {
            throw new IllegalStateException("无法持久化运行检查点", error);
        }
    }

    public RunCheckpoint exclusively(UUID id, Supplier<RunCheckpoint> action) {
        if (!active.add(id)) {
            throw new RunCheckpoint.Conflict("该运行正在执行");
        }
        try {
            return action.get();
        } finally {
            active.remove(id);
        }
    }
}
