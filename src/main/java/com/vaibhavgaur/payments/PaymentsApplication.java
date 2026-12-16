package com.vaibhavgaur.payments;

import com.vaibhavgaur.authserver.AuthServerApplication;
import com.vaibhavgaur.psp.ProcessorSimulatorApplication;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * One image, three roles, chosen by APP_ROLE: the payments API (default), "psp" (the card processor
 * simulator) and "auth" (the local OAuth server standing in for Cognito). Each role lives in its own package,
 * so none of them scans another's beans.
 */
@SpringBootApplication
@EnableScheduling
public class PaymentsApplication {

	public static void main(String[] args) {
		String role = System.getenv().getOrDefault("APP_ROLE", "api");
		switch (role.toLowerCase()) {
			case "psp" -> ProcessorSimulatorApplication.main(args);
			case "auth" -> AuthServerApplication.main(args);
			default -> SpringApplication.run(PaymentsApplication.class, args);
		}
	}

}
