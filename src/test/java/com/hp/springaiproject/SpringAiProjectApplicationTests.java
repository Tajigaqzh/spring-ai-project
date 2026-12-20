package com.hp.springaiproject;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.CommandLineRunner;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

@SpringBootTest(properties = "spring.ai.mcp.client.enabled=false")
class SpringAiProjectApplicationTests {

    @MockitoBean
    CommandLineRunner commandLineRunner;

    @Test
    void contextLoads() {
    }

}
