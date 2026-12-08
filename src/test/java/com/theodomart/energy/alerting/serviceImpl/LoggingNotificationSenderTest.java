package com.theodomart.energy.alerting.serviceImpl;

import static org.assertj.core.api.Assertions.assertThat;

import com.theodomart.energy.alerting.service.Notification;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

@ExtendWith(OutputCaptureExtension.class)
class LoggingNotificationSenderTest {

	@Test
	void eachNotificationIsOneLogLineWithIdsAndText(CapturedOutput output) {
		UUID recipient = UUID.randomUUID();
		UUID alert = UUID.randomUUID();

		new LoggingNotificationSender().send(new Notification(recipient, "TENANT", "CUTOFF", "Your electricity is off",
				"Buy energy to turn it back on.", alert));

		assertThat(output.getOut()).contains("recipientId=" + recipient)
			.contains("audience=TENANT")
			.contains("topic=CUTOFF")
			.contains("alertId=" + alert)
			.contains("subject=\"Your electricity is off\"")
			.contains("message=\"Buy energy to turn it back on.\"");
	}

}
