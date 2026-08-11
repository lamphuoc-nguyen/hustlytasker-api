package xyz.hustlytasker;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class HustlytaskerApiApplication {

	public static void main(String[] args) {
		SpringApplication.run(HustlytaskerApiApplication.class, args);
	}

}
