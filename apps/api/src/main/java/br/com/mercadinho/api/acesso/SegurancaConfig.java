package br.com.mercadinho.api.acesso;

import br.com.mercadinho.api.comum.ErroResposta;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import jakarta.servlet.DispatcherType;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

@Configuration
public class SegurancaConfig {

    @Bean
    org.springframework.security.core.userdetails.UserDetailsService semUsuariosEmMemoria() {
        // Evita o usuário padrão gerado pelo Spring: a autenticação é só pelo token de sessão.
        return nome -> {
            throw new org.springframework.security.core.userdetails.UsernameNotFoundException("indisponível");
        };
    }

    @Bean
    PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    SecurityFilterChain filtros(HttpSecurity http, SessaoService sessoes, ObjectMapper json) throws Exception {
        http
                .csrf(AbstractHttpConfigurer::disable) // API stateless com Bearer, sem cookies
                .httpBasic(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .cors(Customizer.withDefaults())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(a -> a
                        // o redirecionamento interno de erro não é um pedido novo do cliente: sem liberá-lo, qualquer
                        // 404, 405, 415 ou 500 virava 401 "sessão expirada". /error pedido de fora segue protegido.
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .requestMatchers("/api/v1/saude", "/api/v1/auth/login",
                                "/v3/api-docs/**", "/swagger-ui.html", "/swagger-ui/**",
                                "/actuator/health/**").permitAll()
                        .anyRequest().authenticated())
                .exceptionHandling(e -> e
                        .authenticationEntryPoint((req, res, ex) -> escrever(json, res, 401,
                                new ErroResposta("NAO_AUTENTICADO", "Sessão ausente, expirada ou revogada. Entre novamente.")))
                        .accessDeniedHandler((req, res, ex) -> escrever(json, res, 403,
                                new ErroResposta("ACESSO_NEGADO", "Acesso negado."))))
                .addFilterBefore(new AutenticacaoFilter(sessoes), UsernamePasswordAuthenticationFilter.class);
        return http.build();
    }

    private static void escrever(ObjectMapper json, jakarta.servlet.http.HttpServletResponse res, int status,
                                 ErroResposta corpo) throws java.io.IOException {
        res.setStatus(status);
        res.setContentType(MediaType.APPLICATION_JSON_VALUE);
        res.setCharacterEncoding("UTF-8");
        json.writeValue(res.getOutputStream(), corpo);
    }

    @Bean
    OpenAPI openApi() {
        return new OpenAPI()
                .components(new Components().addSecuritySchemes("bearer",
                        new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("bearer")))
                .addSecurityItem(new SecurityRequirement().addList("bearer"));
    }
}
