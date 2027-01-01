package io.github.datagenplorix.commonbase.app;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;

@SpringBootApplication(scanBasePackages = "io.github.datagenplorix.commonbase")
@EntityScan(basePackages = "io.github.datagenplorix.commonbase")
@EnableJpaRepositories(basePackages = "io.github.datagenplorix.commonbase")
public class CommonbaseApplication {

    public static void main(String[] args) {
        SpringApplication.run(CommonbaseApplication.class, args);
    }
}
