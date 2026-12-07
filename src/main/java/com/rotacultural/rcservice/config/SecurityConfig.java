package com.rotacultural.rcservice.config;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import org.springframework.web.util.ServletRequestPathUtils;

import com.rotacultural.rcservice.repositories.UsersRepository;
import jakarta.servlet.DispatcherType;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.access.hierarchicalroles.RoleHierarchy;
import org.springframework.security.access.hierarchicalroles.RoleHierarchyImpl;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.util.Arrays;
import java.util.List;

@Configuration
@EnableWebSecurity
public class SecurityConfig {

    @Value("${cors.allowed-origins:http://localhost:5173,http://127.0.0.1:5173,http://localhost:3000}")
    private String allowedOrigins;

    @Bean
    static RoleHierarchy roleHierarchy() {
        return RoleHierarchyImpl.withDefaultRolePrefix()
                .role("ADMIN").implies("NATIVO")
                .role("NATIVO").implies("USUARIO")
                .build();
    }

    @Bean
    public SecurityFilterChain securityFilterChain(
            HttpSecurity http,
            JwtAuthenticationConverter jwtConverter,
            @Value("${catalog.sync.token:}") String catalogSyncToken,
            @Qualifier("requestMappingHandlerMapping") RequestMappingHandlerMapping handlerMapping
    ) throws Exception {

        http
                .cors(Customizer.withDefaults())
                .csrf(csrf -> csrf.disable())
                .sessionManagement(session -> session
                        .sessionCreationPolicy(SessionCreationPolicy.STATELESS)
                )
                .httpBasic(basic -> basic.disable())
                .formLogin(form -> form.disable())

                .authorizeHttpRequests(auth -> auth
                        // Respostas de erro (400/404/405/500) passam pelo dispatch ERROR; sem isso viravam 401/403
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .requestMatchers(HttpMethod.OPTIONS, "/**").permitAll()
                        .requestMatchers("/catalog/sync/**").hasAnyRole("ADMIN", "CATALOG_SYNC")

                        // Rotas específicas com restrição antes dos wildcards públicos
                        .requestMatchers(HttpMethod.GET, "/places/my").hasRole("NATIVO")
                        .requestMatchers(HttpMethod.GET, "/places/admin", "/places/admin/**").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.PATCH, "/places/*/pending-edit").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.DELETE, "/places/*/pending-edit").hasRole("NATIVO")
                        .requestMatchers(HttpMethod.GET, "/feedbacks/me").hasRole("USUARIO")

                        // Consultas e ações administrativas globais
                        .requestMatchers(
                                HttpMethod.GET,
                                "/user",
                                "/user/trip",
                                "/user/cep/**",
                                "/trip",
                                "/favorites",
                                "/reports",
                                "/preferences",
                                "/itineraries"
                        ).hasRole("ADMIN")
                        .requestMatchers(HttpMethod.PATCH, "/user/*/role").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.PATCH, "/reports/*").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.PUT, "/user/*/role").hasRole("ADMIN")

                        // Rotas públicas - VISITANTE
                        .requestMatchers(
                                HttpMethod.POST,
                                "/auth/login",
                                "/user",
                                "/recommendations/preview"
                        ).permitAll()

                        .requestMatchers(
                                HttpMethod.GET,
                                "/health",
                                "/categories", "/categories/*",
                                "/places", "/places/*", "/places/*/images",
                                "/feedbacks", "/feedbacks/*", "/feedbacks/place/*",
                                "/uploads/**"
                        ).permitAll()

                        .requestMatchers(
                                "/swagger-ui/**",
                                "/swagger-ui.html",
                                "/v3/api-docs/**"
                        ).permitAll()

                        // Autenticação - usuário logado
                        .requestMatchers(HttpMethod.GET, "/auth/me").hasRole("USUARIO")

                        // ADMIN - Categorias e aprovação de locais
                        .requestMatchers("/categories", "/categories/**").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.PATCH, "/places/*/status").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.PUT, "/places/*/status").hasRole("ADMIN")

                        // NATIVO (e ADMIN pela hierarquia) - Cadastro, edição e imagens dos próprios locais
                        .requestMatchers(HttpMethod.POST, "/places", "/places/*/images").hasRole("NATIVO")
                        .requestMatchers(HttpMethod.PUT, "/places/*").hasRole("NATIVO")
                        .requestMatchers(HttpMethod.PATCH, "/places/*/images/*/cover").hasRole("NATIVO")
                        .requestMatchers(HttpMethod.DELETE, "/places/*", "/places/*/images/*").hasRole("NATIVO")

                        // USUARIO (e NATIVO/ADMIN pela hierarquia) - Recursos pessoais (com checagem de propriedade no service)
                        .requestMatchers("/feedbacks", "/feedbacks/**").hasRole("USUARIO")
                        .requestMatchers(HttpMethod.POST, "/reports").hasRole("USUARIO")
                        .requestMatchers(HttpMethod.GET, "/reports/me").hasRole("USUARIO")
                        .requestMatchers(
                                "/user/**",
                                "/trip", "/trip/**",
                                "/favorites", "/favorites/**",
                                "/preferences", "/preferences/**",
                                "/itineraries", "/itineraries/**",
                                "/recommendations", "/recommendations/**"
                        ).hasRole("USUARIO")

                        // Rota inexistente: deixa o Spring responder 404 (ou 405 para método errado).
                        // Endpoints existentes sem regra acima continuam negados.
                        .anyRequest().access(unknownRouteOnly(handlerMapping))
                )

                .addFilterAfter(new CatalogSyncTokenFilter(catalogSyncToken), BearerTokenAuthenticationFilter.class)
                .oauth2ResourceServer(oauth2 -> oauth2
                        .jwt(jwt -> jwt
                                .jwtAuthenticationConverter(jwtConverter)
                        )
                );

        return http.build();
    }

    /**
     * Libera apenas requisições que não correspondem a nenhum endpoint da API.
     * Assim o cliente recebe 404/405 em vez de 401/403 para caminhos que não existem,
     * sem abrir nenhum endpoint real que tenha ficado sem regra.
     */
    static AuthorizationManager<RequestAuthorizationContext> unknownRouteOnly(RequestMappingHandlerMapping handlerMapping) {
        return (authentication, context) -> {
            HttpServletRequest request = context.getRequest();
            Object previousPath = request.getAttribute(ServletRequestPathUtils.PATH_ATTRIBUTE);
            try {
                ServletRequestPathUtils.parseAndCache(request);
                return new AuthorizationDecision(handlerMapping.getHandler(request) == null);
            } catch (HttpRequestMethodNotSupportedException ex) {
                // O caminho existe com outro método: o handler não roda e o Spring devolve 405.
                return new AuthorizationDecision(true);
            } catch (Exception ex) {
                return new AuthorizationDecision(false);
            } finally {
                request.setAttribute(ServletRequestPathUtils.PATH_ATTRIBUTE, previousPath);
            }
        };
    }

    @Bean
    public CorsConfigurationSource corsConfigurationSource() {
        List<String> origins = Arrays.stream(allowedOrigins.split(","))
                .map(String::trim)
                .filter(s -> !s.isBlank())
                .toList();

        CorsConfiguration configuration = new CorsConfiguration();
        configuration.setAllowedOrigins(origins);
        configuration.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        configuration.setAllowedHeaders(List.of("Authorization", "Content-Type", "Accept", "Origin"));
        configuration.setExposedHeaders(List.of("Location"));
        configuration.setAllowCredentials(false);
        configuration.setMaxAge(3600L);

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        CorsConfiguration catalog = new CorsConfiguration(configuration);
        catalog.addAllowedHeader("X-Catalog-Sync-Token");
        source.registerCorsConfiguration("/catalog/sync/**", catalog);
        source.registerCorsConfiguration("/**", configuration);
        return source;
    }

    @Bean
    public JwtAuthenticationConverter jwtAuthenticationConverter(UsersRepository usersRepository) {
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        // Alterações de perfil e exclusões têm efeito imediato, mesmo com JWT ainda válido.
        converter.setJwtGrantedAuthoritiesConverter(jwt -> {
            Long userId;
            try {
                userId = Long.valueOf(jwt.getSubject());
            } catch (NumberFormatException ex) {
                throw new OAuth2AuthenticationException(new OAuth2Error("invalid_token"));
            }
            var user = usersRepository.findById(userId)
                    .orElseThrow(() -> new OAuth2AuthenticationException(new OAuth2Error("invalid_token")));
            return List.of(new SimpleGrantedAuthority("ROLE_" + user.getRole().name()));
        });
        return converter;
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }
}
