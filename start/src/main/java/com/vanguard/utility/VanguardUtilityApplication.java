package com.vanguard.utility;

import org.apache.dubbo.config.spring.context.annotation.EnableDubbo;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@EnableDubbo(scanBasePackages = "com.vanguard.utility")
@SpringBootApplication
@MapperScan("com.vanguard.utility.app.infra.mock.db.mapper")
public class VanguardUtilityApplication {

    public static void main(String[] args) {
        SpringApplication.run(VanguardUtilityApplication.class, args);
    }

}
