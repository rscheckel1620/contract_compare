package org.contractcompare;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class Application {
    public static void main(String[] args) {
        var app = new SpringApplication(Application.class);
        if ("init".equals(System.getenv("APP_ROLE"))) {
            app.setWebApplicationType(WebApplicationType.NONE);
            app.run(args).close();
        } else app.run(args);
    }
}
