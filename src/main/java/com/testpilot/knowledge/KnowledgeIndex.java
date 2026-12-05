package com.testpilot.knowledge;

import org.springframework.ai.document.Document;
import org.springframework.ai.rag.Query;
import org.springframework.ai.rag.retrieval.search.VectorStoreDocumentRetriever;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.filter.FilterExpressionBuilder;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;

public class KnowledgeIndex {
    private final VectorStore vectors;
    private final JdbcTemplate database;
    private final TransactionTemplate transactions;

    public KnowledgeIndex(VectorStore vectors, JdbcTemplate database, TransactionTemplate transactions) {
        this.vectors = vectors;
        this.database = database;
        this.transactions = transactions;
    }

    public Entry add(String project, String filename, String kind, List<String> chunks) {
        UUID id = UUID.randomUUID();
        var documents = IntStream.range(0, chunks.size()).mapToObj(index -> new Document(chunks.get(index),
                Map.of("project_id", project, "document_id", id.toString(), "name", filename,
                        "kind", kind, "section", "片段 " + (index + 1)))).toList();
        transactions.executeWithoutResult(status -> {
            database.update("insert into testpilot_knowledge_documents (id, project, name, kind, chunks) values (?, ?, ?, ?, ?)",
                    id, project, filename, kind, chunks.size());
            for (int start = 0; start < documents.size(); start += 10) {
                vectors.add(documents.subList(start, Math.min(start + 10, documents.size())));
            }
        });
        return new Entry(id, filename, kind, chunks.size());
    }

    public List<Entry> list(String project) {
        return database.query("""
                select id, name, kind, chunks from testpilot_knowledge_documents
                where project = ? order by created_at desc, id
                """, (row, position) -> new Entry(row.getObject("id", UUID.class), row.getString("name"),
                row.getString("kind"), row.getInt("chunks")), project);
    }

    public void remove(String project, UUID id) {
        var filter = new FilterExpressionBuilder();
        transactions.executeWithoutResult(status -> {
            int removed = database.update("delete from testpilot_knowledge_documents where project = ? and id = ?",
                    project, id);
            if (removed > 0) {
                vectors.delete(filter.and(filter.eq("project_id", project), filter.eq("document_id", id.toString())).build());
            }
        });
    }

    public List<Source> retrieve(String project, String requirement) {
        if (Boolean.FALSE.equals(database.queryForObject("select exists (select 1 from testpilot_knowledge_documents where project = ?)",
                Boolean.class, project))) {
            return List.of();
        }
        var filter = new FilterExpressionBuilder().eq("project_id", project).build();
        var retriever = VectorStoreDocumentRetriever.builder().vectorStore(vectors)
                .filterExpression(filter).similarityThreshold(0.48).topK(6).build();
        var matches = retriever.retrieve(new Query(requirement));
        return IntStream.range(0, matches.size()).mapToObj(index -> {
            var document = matches.get(index);
            var metadata = document.getMetadata();
            return new Source("K" + (index + 1), (String) metadata.get("name"), (String) metadata.get("kind"),
                    (String) metadata.get("section"), document.getText());
        }).toList();
    }

    public record Entry(UUID id, String name, String kind, int chunks) {}
    public record Source(String id, String name, String kind, String section, String excerpt) {}
}
