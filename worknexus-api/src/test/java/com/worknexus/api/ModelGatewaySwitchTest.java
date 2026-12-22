package com.worknexus.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.worknexus.pipeline.agent.ModelGateway;
import com.worknexus.pipeline.agent.ModelGatewayConfig;
import com.worknexus.pipeline.agent.StubModelGateway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;

@SpringBootTest
class ModelGatewaySwitchTest {

    @Autowired
    private ModelGateway modelGateway;

    @Autowired
    private ApplicationContext applicationContext;

    @Test
    void shouldUseStubGatewayByDefault() {
        assertTrue(modelGateway instanceof StubModelGateway);
        assertEquals(1, applicationContext.getBeansOfType(ModelGateway.class).size());
        assertEquals(1, applicationContext.getBeansOfType(ModelGatewayConfig.class).size());
    }
}
