package com.rotacultural.rcservice.config;

import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;

@Configuration
@Profile("prod")
public class ProductionSafetyConfig {
    @Bean
    static BeanFactoryPostProcessor productionSafety(Environment environment) {
        return beanFactory -> validate(environment);
    }

    static void validate(Environment env) {
        if (!hasDurableStorage(env)
                || !"validate".equals(env.getProperty("spring.jpa.hibernate.ddl-auto"))
                || env.getProperty("app.seed.demo-users", Boolean.class, false)
                || env.getProperty("app.seed.demo-places", Boolean.class, false)) {
            throw new IllegalStateException(
                    "Produção exige storage durável, schema validate e contas/dados demo desativados");
        }
        if (!hasProtectedDatabaseLink(env)) {
            throw new IllegalStateException("Produção exige DB_URL com sslMode=VERIFY_IDENTITY");
        }
    }

    // Azure Blob, ou disco local declarado como volume persistente (VM própria).
    private static boolean hasDurableStorage(Environment env) {
        String provider = env.getProperty("app.storage.provider");
        if ("azure".equals(provider)) {
            return true;
        }
        return "local".equals(provider)
                && env.getProperty("app.storage.persistent", Boolean.class, false)
                && env.getProperty("app.upload.dir", "").startsWith("/");
    }

    // TLS com verificação de identidade, exceto banco em rede privada de containers.
    private static boolean hasProtectedDatabaseLink(Environment env) {
        String url = env.getProperty("spring.datasource.url", "");
        if (url.matches(".*[?&]sslMode=VERIFY_IDENTITY(&.*)?")) {
            return true;
        }
        // Só nomes de um rótulo (ex.: "mysql"): um host público sempre tem ponto ou colchetes.
        return env.getProperty("app.datasource.private-network", Boolean.class, false)
                && url.matches("jdbc:mysql://[A-Za-z][A-Za-z0-9-]*(:\\d+)?/.*");
    }
}
