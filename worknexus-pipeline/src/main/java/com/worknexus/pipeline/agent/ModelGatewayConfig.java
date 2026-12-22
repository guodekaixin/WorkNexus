package com.worknexus.pipeline.agent;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 模型网关装配：默认 stub（离线可跑），worknexus.model.provider=http 时切换真实 DeepSeek。
 * 保证容器中只有一个 ModelGateway bean。
 */
@Configuration
public class ModelGatewayConfig {

    @Bean
    @ConditionalOnProperty(name = "worknexus.model.provider", havingValue = "http")
    public ModelGateway httpModelGateway(
            @Value("${worknexus.model.base-url:}") String baseUrl,
            @Value("${worknexus.model.api-key:}") String apiKey,
            @Value("${worknexus.model.model-large:}") String modelLarge,
            @Value("${worknexus.model.model-small:}") String modelSmall,
            JdbcTemplate jdbcTemplate) {
        return new HttpModelGateway(baseUrl, apiKey, modelLarge, modelSmall, jdbcTemplate);
    }

    @Bean
    @ConditionalOnProperty(
            name = "worknexus.model.provider", havingValue = "stub", matchIfMissing = true)
    public ModelGateway stubModelGateway(JdbcTemplate jdbcTemplate) {
        return new StubModelGateway(jdbcTemplate);
    }
}
