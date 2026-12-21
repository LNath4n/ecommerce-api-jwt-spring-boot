package com.ecommerce.FerreViky;

import com.ecommerce.FerreViky.configuration.ReservationProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableCaching
@EnableConfigurationProperties(ReservationProperties.class)
@EnableScheduling
public class FerreVikyApplication {
	//Este archivo es el que corre la aplicacion nada mas
	public static void main(String[] args) {
		SpringApplication.run(FerreVikyApplication.class, args);
	}

}
