package app.adera.payment;

import org.springframework.boot.SpringApplication;

/** Runs the service locally against a throw-away Postgres container (no keys: the fake card provider). */
public class TestPaymentServiceApplication {

	public static void main(String[] args) {
		SpringApplication.from(PaymentServiceApplication::main).with(TestcontainersConfiguration.class).run(args);
	}

}
