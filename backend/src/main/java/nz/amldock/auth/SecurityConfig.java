package nz.amldock.auth;

import nz.amldock.common.web.RequestSizeLimitFilter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.util.Arrays;
import java.util.List;

@Configuration
@EnableMethodSecurity
public class SecurityConfig {

    private final JwtAuthenticationFilter jwtFilter;
    private final AuditReadOnlyFilter auditReadOnlyFilter;
    private final InactiveScopeReadOnlyFilter inactiveScopeReadOnlyFilter;
    private final LoginRateLimitFilter loginRateLimitFilter;
    private final RequestSizeLimitFilter requestSizeLimitFilter;

    @Value("${CORS_ORIGINS:http://localhost:5173,http://127.0.0.1:5173,https://amldock.com,https://dev.amldock.com}")
    private String allowedOrigins;

    public SecurityConfig(JwtAuthenticationFilter jwtFilter, AuditReadOnlyFilter auditReadOnlyFilter,
                          InactiveScopeReadOnlyFilter inactiveScopeReadOnlyFilter,
                          LoginRateLimitFilter loginRateLimitFilter,
                          RequestSizeLimitFilter requestSizeLimitFilter) {
        this.jwtFilter = jwtFilter;
        this.auditReadOnlyFilter = auditReadOnlyFilter;
        this.inactiveScopeReadOnlyFilter = inactiveScopeReadOnlyFilter;
        this.loginRateLimitFilter = loginRateLimitFilter;
        this.requestSizeLimitFilter = requestSizeLimitFilter;
    }

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        http
                .csrf(csrf -> csrf.disable())
                .cors(c -> c.configurationSource(corsConfigurationSource()))
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .exceptionHandling(e -> e.authenticationEntryPoint(new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/api/auth/otp/request", "/api/auth/otp/verify",
                                "/api/auth/admin/login", "/api/auth/admin/verify",
                                "/api/auth/refresh",
                                // Native mobile app. Logout is open so a token whose access JWT
                                // has expired can still be revoked; holding it is the proof.
                                "/api/auth/mobile/otp/verify", "/api/auth/mobile/refresh",
                                "/api/auth/mobile/logout",
                                // The public website's contact form; throttled per IP.
                                "/api/contact",
                                // A customer's upload link. The link is the proof, checked by
                                // GuestUploadService; throttled per IP.
                                "/api/public/upload-link", "/api/public/upload-link/**").permitAll()
                        // Load-balancer probes, plus the Prometheus scrape. Prometheus is exposed only
                        // by profiles that also move actuator to a separate management port, which
                        // is reachable inside the VPC/compose network only, never via the ALB.
                        .requestMatchers("/actuator/health", "/actuator/health/**",
                                "/actuator/prometheus").permitAll()
                        // Documents section (compliance registers + review schedules) lives outside
                        // the CDD workspace — restricted to the full-workspace roles. Stricter
                        // per-endpoint rules (e.g. delete) still apply on top via @PreAuthorize.
                        // AUDIT appears on every section below: it reads all of them, and
                        // AuditReadOnlyFilter — not these matchers — is what stops it writing.
                        .requestMatchers("/api/compliance-documents", "/api/compliance-documents/**",
                                "/api/document-reviews", "/api/document-reviews/**")
                        .hasAnyRole("ROOT", "AML_COMPLIANCE_OFFICER", "AML_SUPPORT_OFFICER", "SENIOR_MANAGER", "AUDIT")
                        // Reporting > International Fund Transaction Register — the one section
                        // FINANCE works in.
                        .requestMatchers("/api/international-fund-transactions",
                                "/api/international-fund-transactions/**")
                        .hasAnyRole("ROOT", "AML_COMPLIANCE_OFFICER", "AML_SUPPORT_OFFICER", "SENIOR_MANAGER", "AUDIT", "FINANCE")
                        // Reporting > Management Reports — firm-level staff over their firm; AUDIT and
                        // FINANCE over the branches they hold seats in; SALES_MANAGER over its own
                        // branch (ManagementReportService). No other branch line staff.
                        .requestMatchers("/api/reports", "/api/reports/**")
                        .hasAnyRole("ROOT", "AML_COMPLIANCE_OFFICER", "AML_SUPPORT_OFFICER", "SENIOR_MANAGER", "AUDIT", "FINANCE",
                                "SALES_MANAGER")
                        // Reporting > Suspicious Activity Register — deliberately no FINANCE.
                        .requestMatchers("/api/suspicious-activities",
                                "/api/suspicious-activities/**")
                        .hasAnyRole("ROOT", "AML_COMPLIANCE_OFFICER", "AML_SUPPORT_OFFICER", "SENIOR_MANAGER", "AUDIT")
                        // AML Training > Providers. Sessions are deliberately NOT listed here:
                        // branch staff need to read their own assignments and mark them
                        // complete, so those endpoints are gated per method instead.
                        .requestMatchers("/api/training-providers",
                                "/api/training-providers/**")
                        .hasAnyRole("ROOT", "AML_COMPLIANCE_OFFICER", "AML_SUPPORT_OFFICER", "SENIOR_MANAGER", "AUDIT")
                        .anyRequest().authenticated()
                )
                .addFilterBefore(requestSizeLimitFilter, UsernamePasswordAuthenticationFilter.class)
                // Throttle the public sign-in endpoints before anything else touches the request.
                .addFilterBefore(loginRateLimitFilter, UsernamePasswordAuthenticationFilter.class)
                .addFilterBefore(jwtFilter, UsernamePasswordAuthenticationFilter.class)
                // After the JWT filter, so the principal's role is resolved by the time it runs.
                .addFilterAfter(auditReadOnlyFilter, JwtAuthenticationFilter.class)
                .addFilterAfter(inactiveScopeReadOnlyFilter, AuditReadOnlyFilter.class);
        return http.build();
    }

    @Bean
    public CorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration config = new CorsConfiguration();
        config.setAllowedOriginPatterns(Arrays.stream(allowedOrigins.split(","))
                .map(String::trim)
                .filter(origin -> !origin.isBlank())
                .toList());
        config.setAllowedMethods(List.of("GET", "POST", "PATCH", "PUT", "DELETE", "OPTIONS"));
        config.setAllowedHeaders(List.of("*"));
        config.setAllowCredentials(true);
        UrlBasedCorsConfigurationSource src = new UrlBasedCorsConfigurationSource();
        src.registerCorsConfiguration("/**", config);
        return src;
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    public AuthenticationManager authenticationManager(UserDetailsService uds, PasswordEncoder encoder) {
        DaoAuthenticationProvider provider = new DaoAuthenticationProvider(uds);
        provider.setPasswordEncoder(encoder);
        return new org.springframework.security.authentication.ProviderManager(provider);
    }
}
