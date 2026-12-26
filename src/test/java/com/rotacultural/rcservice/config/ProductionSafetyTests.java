package com.rotacultural.rcservice.config;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ProductionSafetyTests {
    private MockEnvironment validEnvironment() {
        return new MockEnvironment().withProperty("app.storage.provider", "azure")
                .withProperty("spring.jpa.hibernate.ddl-auto", "validate")
                .withProperty("spring.datasource.url", "jdbc:mysql://example/db?sslMode=VERIFY_IDENTITY");
    }

    @Test
    void productionMustRejectUnsafeOverrides() {
        assertThatCode(() -> ProductionSafetyConfig.validate(validEnvironment())).doesNotThrowAnyException();
        for (String key : new String[]{"app.seed.demo-users", "app.seed.demo-places"}) {
            assertThatThrownBy(() -> ProductionSafetyConfig.validate(validEnvironment().withProperty(key, "true")))
                    .isInstanceOf(IllegalStateException.class);
        }
        assertThatThrownBy(() -> ProductionSafetyConfig.validate(validEnvironment().withProperty("app.storage.provider", "local")))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> ProductionSafetyConfig.validate(validEnvironment().withProperty("spring.jpa.hibernate.ddl-auto", "update")))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> ProductionSafetyConfig.validate(validEnvironment().withProperty("spring.datasource.url", "jdbc:mysql://example/db?useSSL=true")))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void localStorageRequiresDeclaredPersistentAbsoluteVolume() {
        MockEnvironment local = validEnvironment().withProperty("app.storage.provider", "local")
                .withProperty("app.storage.persistent", "true")
                .withProperty("app.upload.dir", "/app/uploads");
        assertThatCode(() -> ProductionSafetyConfig.validate(local)).doesNotThrowAnyException();
        assertThatThrownBy(() -> ProductionSafetyConfig.validate(local.withProperty("app.upload.dir", "uploads")))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void unverifiedDatabaseLinkIsOnlyAllowedInsideAPrivateNetwork() {
        String internal = "jdbc:mysql://mysql:3306/rotacultural?sslMode=PREFERRED";
        assertThatThrownBy(() -> ProductionSafetyConfig.validate(
                validEnvironment().withProperty("spring.datasource.url", internal)))
                .isInstanceOf(IllegalStateException.class);
        assertThatCode(() -> ProductionSafetyConfig.validate(validEnvironment()
                .withProperty("app.datasource.private-network", "true")
                .withProperty("spring.datasource.url", internal))).doesNotThrowAnyException();
        assertThatThrownBy(() -> ProductionSafetyConfig.validate(validEnvironment()
                .withProperty("app.datasource.private-network", "true")
                .withProperty("spring.datasource.url", "jdbc:mysql://db.example.com/rotacultural")))
                .isInstanceOf(IllegalStateException.class);
    }
}
