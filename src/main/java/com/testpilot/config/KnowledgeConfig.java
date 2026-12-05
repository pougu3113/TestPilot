package com.testpilot.config;

import com.testpilot.knowledge.KnowledgeIndex;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.vectorstore.pgvector.PgVectorStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

@Configuration
@ConditionalOnProperty(name = "testpilot.knowledge.enabled", havingValue = "true")
public class KnowledgeConfig {
    @Bean
    KnowledgeIndex knowledgeIndex(EmbeddingModel embedding,
                                  @Value("${testpilot.knowledge.jdbc-url}") String url,
                                  @Value("${testpilot.knowledge.username}") String username,
                                  @Value("${testpilot.knowledge.password}") String password,
                                  @Value("${testpilot.knowledge.dimensions:1024}") int dimensions) {
        var source = new DriverManagerDataSource(url, username, password);
        var jdbc = new JdbcTemplate(source);
        var store = PgVectorStore.builder(jdbc, embedding).dimensions(dimensions)
                .indexType(PgVectorStore.PgIndexType.HNSW).vectorTableName("testpilot_knowledge_vectors")
                .initializeSchema(true).build();
        store.afterPropertiesSet();
        jdbc.execute("""
                create table if not exists testpilot_knowledge_documents (
                    id uuid primary key, project text not null, name text not null, kind text not null,
                    chunks integer not null, created_at timestamp with time zone not null default now()
                )
                """);
        jdbc.execute("create index if not exists testpilot_knowledge_project on testpilot_knowledge_documents (project, created_at)");
        return new KnowledgeIndex(store, jdbc, new TransactionTemplate(new DataSourceTransactionManager(source)));
    }
}
