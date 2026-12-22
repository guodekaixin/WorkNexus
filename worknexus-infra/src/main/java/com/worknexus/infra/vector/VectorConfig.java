package com.worknexus.infra.vector;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 向量检索装配：vector.provider=stub 默认离线；qdrant 时启用 Qdrant REST 服务。
 */
@Configuration
public class VectorConfig {

    @Value("${vector.provider:stub}")
    private String provider;

    @Value("${vector.qdrant-url:http://localhost:6333}")
    private String qdrantUrl;

    @Bean
    public EmbeddingService embeddingService() {
        return new EmbeddingService();
    }

    @Bean
    public VectorStoreService vectorStoreService(EmbeddingService embeddingService) {
        return new VectorStoreService(embeddingService, provider, qdrantUrl);
    }
}
