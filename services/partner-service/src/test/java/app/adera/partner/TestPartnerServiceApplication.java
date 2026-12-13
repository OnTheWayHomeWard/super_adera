package app.adera.partner;

import org.springframework.boot.SpringApplication;

public class TestPartnerServiceApplication {

	public static void main(String[] args) {
		SpringApplication.from(PartnerServiceApplication::main).with(TestcontainersConfiguration.class).run(args);
	}

}
