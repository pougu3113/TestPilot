package com.testpilot;

import com.testpilot.knowledge.KnowledgeDocumentParser;
import com.testpilot.knowledge.KnowledgeIndex;
import com.testpilot.openapi.OpenApiParser;
import com.testpilot.planner.TestPlanner;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class KnowledgeWorkflowTest {
    @Test
    void tikaReadsPdfAndChineseMarkdown() throws Exception {
        var parser = new KnowledgeDocumentParser();
        var text = "# 业务规则\n重复申请只生成一条记录。\n";
        assertTrue(parser.parse("rules.md", new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)))
                .getFirst().contains("只生成一条记录"));
        var output = new ByteArrayOutputStream();
        try (var document = new PDDocument()) {
            var page = new PDPage();
            document.addPage(page);
            try (var content = new PDPageContentStream(document, page)) {
                content.beginText();
                content.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                content.newLineAtOffset(24, 700);
                content.showText("Contract evidence");
                content.endText();
            }
            document.save(output);
        }
        assertTrue(parser.parse("response.pdf", new ByteArrayInputStream(output.toByteArray()))
                .getFirst().contains("Contract evidence"));
    }

    @Test
    void modularRagScopesVectorRetrievalAndToolReadsOnlySelectedSources() {
        var database = mock(JdbcTemplate.class);
        when(database.queryForObject(anyString(), eq(Boolean.class), eq("project-alpha"))).thenReturn(true);
        var vectors = mock(VectorStore.class);
        when(vectors.similaritySearch(any(SearchRequest.class))).thenReturn(List.of(
                new Document("重复申请应复用已有记录", Map.of("name", "rules.md", "kind", "business", "section", "片段 1"))));

        var index = new KnowledgeIndex(vectors, database, mock(TransactionTemplate.class));
        var sources = index.retrieve("project-alpha", "验证重复申请");
        verify(vectors).similaritySearch(argThat((SearchRequest query) ->
                query.getTopK() == 6 && query.getFilterExpression().toString().contains("project-alpha")));
        assertEquals("rules.md", sources.getFirst().name());
        var tool = new TestPlanner.KnowledgeLookup(sources);
        assertEquals("重复申请应复用已有记录", tool.read("K1").getFirst().excerpt());
        assertTrue(tool.read("K2").isEmpty());
    }

    @Test
    void plannerReturnsServerOwnedSourcesForReferencedBusinessCases() {
        var knowledge = mock(KnowledgeIndex.class);
        when(knowledge.retrieve("builtin", "验证重复申请")).thenReturn(List.of(
                new KnowledgeIndex.Source("K1", "rules.md", "business", "片段 1", "重复申请复用同一记录")));
        ObjectProvider<KnowledgeIndex> provider = new StaticListableBeanFactory(Map.of("index", knowledge))
                .getBeanProvider(KnowledgeIndex.class);
        var model = mock(ChatModel.class);
        when(model.getOptions()).thenReturn(ChatOptions.builder().build());
        when(model.call(any(Prompt.class))).thenReturn(new ChatResponse(List.of(new Generation(new AssistantMessage("""
                {"taskName":"验证业务约束","testCases":[{"caseId":"A","caseName":"重复申请","operationId":"apply",
                "request":{"operationId":"apply"},"knowledgeIds":["K1"]}],"warnings":[]}
                """)))));
        var registry = new OpenApiParser().registry("""
                openapi: 3.0.3
                info: {title: Test, version: "1"}
                paths:
                  /application:
                    get:
                      operationId: apply
                      responses:
                        "200": {description: OK}
                """);
        var plan = new TestPlanner(ChatClient.builder(model), provider)
                .plan(registry, registry.listApis(), "验证重复申请", null, null, "builtin", message -> {});
        verify(model).call(argThat((Prompt prompt) -> prompt.getContents().contains("重复申请复用同一记录")));
        assertEquals("rules.md", plan.knowledgeSources().getFirst().name());
        assertEquals(List.of("K1"), plan.testCases().getFirst().knowledgeIds());
    }
}
