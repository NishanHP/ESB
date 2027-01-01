package com.swiftlogic.esb;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.openfeign.EnableFeignClients;
import org.springframework.data.jpa.repository.config.EnableJpaAuditing;
import org.springframework.integration.annotation.IntegrationComponentScan;
import org.springframework.integration.config.EnableIntegration;
import org.springframework.kafka.annotation.EnableKafka;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.transaction.annotation.EnableTransactionManagement;


@SpringBootApplication
@EnableIntegration
@EnableKafka
@EnableAsync
@EnableScheduling
@EnableFeignClients
@EnableTransactionManagement
@EnableJpaAuditing
@IntegrationComponentScan
public class EsbApplication {

	public static void main(String[] args) {
		SpringApplication.run(EsbApplication.class, args);
	}

}
