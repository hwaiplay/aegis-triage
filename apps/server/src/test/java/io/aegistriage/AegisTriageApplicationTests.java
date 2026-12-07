package io.aegistriage;

import static org.assertj.core.api.Assertions.assertThat;

import javax.sql.DataSource;
import io.aegistriage.triage.TriageSourceRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {"aegis.ai.enabled=false", "aegis.decision.enabled=false", "aegis.notification.enabled=false", "aegis.approval.enabled=false"})
class AegisTriageApplicationTests {

    @Autowired
    private ApplicationContext context;

    @Test
    void contextLoadsWithoutDatabase() {

        assertThat(context.getBeansOfType(DataSource.class)).isEmpty();
        assertThat(context.getBeansOfType(TriageSourceRepository.class)).isEmpty();
        assertThat(context.containsBean("triageEventController")).isFalse();
        assertThat(context.containsBean("triageAccessFilter")).isFalse();
        assertThat(context.containsBean("healthEndpoint")).isFalse();
    }
}
