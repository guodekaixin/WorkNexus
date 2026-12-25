package com.worknexus.api;

import com.worknexus.infra.rbac.CeoInitializer;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Import;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
@Import(CeoInitializer.class)
public class WorkNexusApplication {

    public static void main(String[] args) {
        SpringApplication.run(WorkNexusApplication.class, args);
    }
}
