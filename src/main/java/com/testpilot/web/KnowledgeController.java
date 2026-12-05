package com.testpilot.web;

import com.testpilot.knowledge.KnowledgeDocumentParser;
import com.testpilot.knowledge.KnowledgeIndex;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@RestController
@RequestMapping("/api/knowledge/{project}")
public class KnowledgeController {
    private final ObjectProvider<KnowledgeIndex> indexes;
    private final KnowledgeDocumentParser parser;

    public KnowledgeController(ObjectProvider<KnowledgeIndex> indexes, KnowledgeDocumentParser parser) {
        this.indexes = indexes;
        this.parser = parser;
    }

    @GetMapping
    public Inventory inventory(@PathVariable String project) {
        validateProject(project);
        var index = indexes.getIfAvailable();
        return new Inventory(index != null, index == null ? List.of() : index.list(project));
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public KnowledgeIndex.Entry upload(@PathVariable String project, @RequestParam MultipartFile file,
                                       @RequestParam(defaultValue = "business") String kind) throws IOException {
        validateProject(project);
        var index = requiredIndex();
        if (!Set.of("business", "response").contains(kind) || file.isEmpty() || file.getSize() > 8_000_000) {
            throw new IllegalArgumentException("请选择资料类型和 8 MB 以内的文件");
        }
        String name = file.getOriginalFilename() == null ? "" : file.getOriginalFilename().replace('\\', '/');
        name = name.substring(name.lastIndexOf('/') + 1);
        if (name.isBlank() || name.length() > 160 || name.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("文件名无效或过长");
        }
        try (var input = file.getInputStream()) {
            return index.add(project, name, kind, parser.parse(name, input));
        }
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void remove(@PathVariable String project, @PathVariable UUID id) {
        validateProject(project);
        requiredIndex().remove(project, id);
    }

    private KnowledgeIndex requiredIndex() {
        var index = indexes.getIfAvailable();
        if (index == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "知识库未启用");
        }
        return index;
    }

    public static void validateProject(String project) {
        if (project == null || !project.matches("builtin|[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}")) {
            throw new IllegalArgumentException("项目标识无效");
        }
    }

    @ResponseStatus(HttpStatus.BAD_REQUEST)
    @ExceptionHandler(IllegalArgumentException.class)
    Map<String, String> invalid(IllegalArgumentException error) {
        return Map.of("error", error.getMessage());
    }

    public record Inventory(boolean enabled, List<KnowledgeIndex.Entry> documents) {}
}
