package io.aegistriage.triage.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class ProductionConfigurationTests {

    @Test
    void productionIncludesDatabaseAndKeepsRequiredAuthentication() {

        configuration().run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getEnvironment().getActiveProfiles()).containsExactly("prod", "db");
            assertThat(context).hasSingleBean(TriageApiSettings.class);
            assertThat(context.getEnvironment().getProperty("spring.jpa.hibernate.ddl-auto"))
                    .isEqualTo("validate");
            assertThat(context.getEnvironment().getProperty("spring.jpa.open-in-view", Boolean.class)).isFalse();
        });
        configuration().withPropertyValues("aegis.triage.operator-token-hash=")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void productionRejectsLocalProfile() {

        configuration().withPropertyValues("spring.profiles.active=local,prod")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void productionTlsPropertiesOverrideConflictingUrlOptionsInInstalledConnector() throws Exception {

        configuration().withPropertyValues("AEGIS_DB_TRUSTSTORE_PASSWORD=synthetic-truststore-password")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    Map<String, String> configured = Binder.get(context.getEnvironment()).bind(
                            "spring.datasource.hikari.data-source-properties",
                            Bindable.mapOf(String.class, String.class)).get();
                    Properties properties = new Properties();
                    properties.putAll(configured);
                    Class<?> connectionUrl = Class.forName("com.mysql.cj.conf.ConnectionUrl");
                    Object url = connectionUrl.getMethod("getConnectionUrlInstance", String.class, Properties.class)
                            .invoke(null, "jdbc:mysql://db.invalid/test?sslMode=DISABLED&fallbackToSystemTrustStore=true",
                                    properties);
                    Object host = connectionUrl.getMethod("getMainHost").invoke(url);
                    Map<?, ?> effective = (Map<?, ?>) host.getClass().getMethod("getHostProperties").invoke(host);
                    assertThat(effective.get("sslMode")).isEqualTo("VERIFY_IDENTITY");
                    assertThat(effective.get("trustCertificateKeyStoreType")).isEqualTo("PKCS12");
                    assertThat(effective.get("trustCertificateKeyStoreUrl"))
                            .isEqualTo("file:/run/secrets/mysql-truststore.p12");
                    assertThat(effective.get("fallbackToSystemTrustStore")).isEqualTo("false");
                    assertThat(effective.get("connectTimeout")).isEqualTo("2000");
                    assertThat(effective.get("socketTimeout")).isEqualTo("3000");
                });
    }

    @Test
    void productionDoesNotAcceptMissingOrBlankTruststorePassword() {

        configuration().withPropertyValues("AEGIS_DB_TRUSTSTORE_PASSWORD=")
                .run(context -> assertThat(context).hasFailed());
        baseConfiguration().run(context -> assertThat(context).hasFailed());
    }

    private ApplicationContextRunner configuration() {

        return baseConfiguration().withPropertyValues("AEGIS_DB_TRUSTSTORE_PASSWORD=synthetic-truststore-password");
    }

    private ApplicationContextRunner baseConfiguration() {

        return new ApplicationContextRunner()
                .withInitializer(new ConfigDataApplicationContextInitializer())
                .withUserConfiguration(TriageApiConfiguration.class)
                .withPropertyValues(
                        "spring.profiles.active=prod",
                        "aegis.triage.operator-token-hash=" + "b".repeat(64),
                        "aegis.triage.active-key-id=k1",
                        "aegis.triage.payload-keys.k1=" + "c".repeat(64));
    }
}
