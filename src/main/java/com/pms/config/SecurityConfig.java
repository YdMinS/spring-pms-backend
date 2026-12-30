package com.pms.config;

import com.pms.security.JwtAuthenticationEntryPoint;
import com.pms.security.JwtAuthenticationFilter;
import com.pms.security.AccessDeniedHandlerImpl;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import java.util.Arrays;
import java.util.List;

@Configuration
@EnableWebSecurity
@EnableMethodSecurity
@RequiredArgsConstructor
public class SecurityConfig {

    private final JwtAuthenticationFilter jwtAuthenticationFilter;
    private final JwtAuthenticationEntryPoint jwtAuthenticationEntryPoint;
    private final AccessDeniedHandlerImpl accessDeniedHandler;

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
        http
                .cors(cors -> cors.configurationSource(corsConfigurationSource()))
                .authorizeHttpRequests(authz -> authz
                        .requestMatchers("/api/auth/login").permitAll()
                        .requestMatchers("/api/auth/refresh").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/users").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/users/check-email").permitAll()
                        .requestMatchers("/api/health", "/swagger-ui.html", "/swagger-ui/**", "/v3/api-docs/**").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/products").authenticated()
                        .requestMatchers(HttpMethod.GET, "/api/products/{id}").authenticated()
                        .requestMatchers(HttpMethod.PATCH, "/api/users/*/role").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.GET, "/api/users/**").authenticated()
                        .requestMatchers(HttpMethod.PATCH, "/api/users/**").hasAnyRole("USER", "ADMIN")
                        .requestMatchers(HttpMethod.DELETE, "/api/users/**").hasAnyRole("USER", "ADMIN")
                        .requestMatchers(HttpMethod.POST, "/api/products").hasRole("ADMIN")
                        // Product merge (FEATURE_2609_69): the POST matcher above is an exact match, so
                        // without this line /api/products/merge falls through to anyRequest().authenticated()
                        // and a plain user could merge products.
                        .requestMatchers(HttpMethod.POST, "/api/products/merge").hasRole("ADMIN")
                        // Merge preview (FEATURE_2611_09 / D28): same reason — an exact matcher of its own.
                        .requestMatchers(HttpMethod.POST, "/api/products/merge/preview").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.PATCH, "/api/products/**").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.DELETE, "/api/products/**").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.PUT, "/api/products/*/image").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.GET, "/api/products/*/image").authenticated()
                        // Product usage (FEATURE_2609_69): `/api/products/{id}` above matches ONE segment only,
                        // so without this line the endpoint falls through to anyRequest().authenticated().
                        .requestMatchers(HttpMethod.GET, "/api/products/*/usage").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.DELETE, "/api/products/*/image").hasRole("ADMIN")
                        // Carrier master: GET readable by any authenticated user (dropdown source),
                        // writes ADMIN only. More specific rules must precede the /api/admin/** globals.
                        .requestMatchers(HttpMethod.GET, "/api/admin/carriers").authenticated()
                        .requestMatchers(HttpMethod.GET, "/api/admin/carriers/**").authenticated()
                        .requestMatchers("/api/admin/carriers/**").hasRole("ADMIN")
                        // Purchase places (FEATURE_2609_76 / D14): the list is read by every product form (web ·
                        // mobile, any role); POST/PUT/DELETE fall through to the /api/admin/** ADMIN rules below.
                        .requestMatchers(HttpMethod.GET, "/api/admin/purchase-places").authenticated()
                        // Purchase settings (FEATURE_2610_09 / D71 · D72): web and mobile menus read the stock link
                        // switch for every role; PUT falls through to the /api/admin/** ADMIN rules below.
                        .requestMatchers(HttpMethod.GET, "/api/admin/purchase-settings").authenticated()
                        .requestMatchers(HttpMethod.POST, "/api/admin/**").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.GET, "/api/admin/**").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.PATCH, "/api/admin/**").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.PUT, "/api/admin/**").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.DELETE, "/api/admin/**").hasRole("ADMIN")
                        .anyRequest().authenticated()
                )
                .csrf(csrf -> csrf.disable())
                .sessionManagement(session -> session
                        .sessionCreationPolicy(SessionCreationPolicy.STATELESS)
                )
                .exceptionHandling(exceptionHandling -> exceptionHandling
                        .authenticationEntryPoint(jwtAuthenticationEntryPoint)
                        .accessDeniedHandler(accessDeniedHandler)
                )
                .addFilterBefore(jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter.class);

        return http.build();
    }

    @Bean
    public CorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration configuration = new CorsConfiguration();
        configuration.setAllowedOrigins(Arrays.asList("*"));
        configuration.setAllowedMethods(Arrays.asList("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        configuration.setAllowedHeaders(Arrays.asList("*"));
        // The web runs on another host and reads the download file name from this header (FEATURE_2612_19 / R10).
        configuration.setExposedHeaders(List.of(HttpHeaders.CONTENT_DISPOSITION));
        configuration.setAllowCredentials(false);
        configuration.setMaxAge(3600L);

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", configuration);
        return source;
    }
}
