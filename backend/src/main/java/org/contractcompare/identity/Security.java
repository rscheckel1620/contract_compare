package org.contractcompare.identity;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Instant;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import org.springframework.web.filter.OncePerRequestFilter;

@Configuration
public class Security {
    @Bean
    @org.springframework.core.annotation.Order(1)
    @ConditionalOnProperty(name = "app.role", havingValue = "api", matchIfMissing = true)
    SecurityFilterChain applications(HttpSecurity http, ApiApplications apps) throws Exception {
        return http.securityMatcher(q -> q.getHeader("Authorization") != null)
                .csrf(c -> c.disable())
                .requestCache(c -> c.disable())
                .sessionManagement(
                        c ->
                                c.sessionCreationPolicy(
                                        org.springframework.security.config.http
                                                .SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(a -> a.anyRequest().authenticated())
                .exceptionHandling(
                        c ->
                                c.authenticationEntryPoint(
                                        (q, s, e) -> json(s, 401, "INVALID_API_KEY", "需要有效的应用凭据")))
                .addFilterBefore(
                        new OncePerRequestFilter() {
                            @Override
                            protected void doFilterInternal(
                                    HttpServletRequest q, HttpServletResponse s, FilterChain chain)
                                    throws ServletException, IOException {
                                try {
                                    String header = q.getHeader("Authorization");
                                    if (!header.startsWith("Bearer "))
                                        throw new org.contractcompare.common.AppException(
                                                401, "INVALID_API_KEY", "使用 Bearer 应用凭据");
                                    String path = q.getRequestURI(),
                                            method = q.getMethod(),
                                            scope = null;
                                    boolean write =
                                            !java.util.Set.of("GET", "HEAD").contains(method);
                                    if (path.matches(
                                            "/api/v1/files(?:/[^/]+(?:/(?:content|preview))?)?"))
                                        scope = write ? "files:write" : "files:read";
                                    else if (path.matches(
                                            "/api/v1/comparisons(?:/[^/]+(?:/(?:result|differences|cancel|reports))?)?"))
                                        scope = write ? "comparisons:write" : "comparisons:read";
                                    else if (path.matches("/api/v1/reports/[^/]+(?:/content)?")
                                            && !write) scope = "reports:read";
                                    if (method.equals("DELETE") && scope != null)
                                        scope = "resources:delete";
                                    var grant =
                                            apps.authenticate(header.substring(7), scope, write);
                                    var authentication =
                                            new org.springframework.security.authentication
                                                    .UsernamePasswordAuthenticationToken(
                                                    grant.username(),
                                                    null,
                                                    java.util.List.of(
                                                            new org.springframework.security.core
                                                                    .authority
                                                                    .SimpleGrantedAuthority(
                                                                    "ROLE_APP")));
                                    SecurityContextHolder.getContext()
                                            .setAuthentication(authentication);
                                    chain.doFilter(q, s);
                                } catch (org.contractcompare.common.AppException e) {
                                    if (e.status == 429) s.setHeader("Retry-After", "60");
                                    json(s, e.status, e.code, e.getMessage());
                                } finally {
                                    SecurityContextHolder.clearContext();
                                }
                            }
                        },
                        AnonymousAuthenticationFilter.class)
                .build();
    }

    @Bean
    @ConditionalOnProperty(name = "app.role", havingValue = "api", matchIfMissing = true)
    SecurityFilterChain api(HttpSecurity http, Users users, Oidc oidc, LoginThrottle throttle)
            throws Exception {
        var provider = new DaoAuthenticationProvider(users);
        provider.setPasswordEncoder(users.encoder());
        var resolver =
                new org.springframework.security.oauth2.client.web
                        .DefaultOAuth2AuthorizationRequestResolver(oidc, "/oauth2/authorization");
        resolver.setAuthorizationRequestCustomizer(
                org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestCustomizers
                        .withPkce());
        http.oauth2Login(
                o ->
                        o.loginPage("/")
                                .clientRegistrationRepository(oidc)
                                .authorizedClientRepository(
                                        new org.springframework.security.oauth2.client.web
                                                .HttpSessionOAuth2AuthorizedClientRepository())
                                .authorizationEndpoint(
                                        a -> a.authorizationRequestResolver(resolver))
                                .userInfoEndpoint(u -> u.oidcUserService(oidc::load))
                                .successHandler(
                                        (q, s, a) -> {
                                            var user = users.byName(a.getName());
                                            users.loginSucceeded(user);
                                            var session = q.getSession();
                                            session.setAttribute(
                                                    "securityVersion", user.securityVersion());
                                            session.setAttribute(
                                                    "authenticatedAt",
                                                    Instant.now().toEpochMilli());
                                            s.sendRedirect("/");
                                        })
                                .failureHandler((q, s, e) -> s.sendRedirect("/?auth_error=oidc")));
        http.headers(h -> h.frameOptions(f -> f.sameOrigin()))
                .authenticationProvider(provider)
                .authorizeHttpRequests(
                        a ->
                                a.requestMatchers(
                                                "/actuator/health/**",
                                                "/api/v1/auth/csrf",
                                                "/api/v1/auth/login",
                                                "/api/v1/auth/oidc",
                                                "/oauth2/**",
                                                "/login/oauth2/**")
                                        .permitAll()
                                        .anyRequest()
                                        .authenticated())
                .requestCache(c -> c.disable())
                .exceptionHandling(
                        c ->
                                c.authenticationEntryPoint(
                                                (q, s, e) ->
                                                        json(s, 401, "UNAUTHENTICATED", "请先登录"))
                                        .accessDeniedHandler(
                                                (q, s, e) ->
                                                        json(
                                                                s,
                                                                403,
                                                                "FORBIDDEN",
                                                                "操作无权执行或安全凭据已过期，请刷新后重试")))
                .formLogin(
                        f ->
                                f.loginProcessingUrl("/api/v1/auth/login")
                                        .successHandler(
                                                (q, s, a) -> {
                                                    var user = users.byName(a.getName());
                                                    users.loginSucceeded(user);
                                                    var session = q.getSession();
                                                    session.setAttribute(
                                                            "securityVersion",
                                                            user.securityVersion());
                                                    session.setAttribute(
                                                            "authenticatedAt",
                                                            Instant.now().toEpochMilli());
                                                    s.setContentType("application/json");
                                                    s.getWriter().write("{}");
                                                })
                                        .failureHandler(
                                                (q, s, e) -> {
                                                    users.loginFailed(q.getParameter("username"));
                                                    json(
                                                            s,
                                                            401,
                                                            "LOGIN_FAILED",
                                                            "账号、密码不正确，或账号暂时不可用");
                                                }))
                .logout(
                        l ->
                                l.logoutUrl("/api/v1/auth/logout")
                                        .logoutSuccessHandler((q, s, a) -> s.setStatus(204)))
                .addFilterBefore(
                        new OncePerRequestFilter() {
                            @Override
                            protected void doFilterInternal(
                                    HttpServletRequest q, HttpServletResponse s, FilterChain chain)
                                    throws ServletException, IOException {
                                if (q.getRequestURI().equals("/api/v1/auth/login")
                                        && q.getMethod().equals("POST")
                                        && !throttle.allowed(
                                                org.contractcompare.common.RequestAudit
                                                        .sourceIp())) {
                                    s.setHeader("Retry-After", "60");
                                    json(s, 429, "LOGIN_RATE_LIMIT", "登录尝试过于频繁，请稍后重试");
                                    return;
                                }
                                chain.doFilter(q, s);
                            }
                        },
                        org.springframework.security.web.authentication
                                .UsernamePasswordAuthenticationFilter.class)
                .addFilterAfter(
                        new OncePerRequestFilter() {
                            @Override
                            protected void doFilterInternal(
                                    HttpServletRequest q, HttpServletResponse s, FilterChain chain)
                                    throws ServletException, IOException {
                                var a = SecurityContextHolder.getContext().getAuthentication();
                                if (a != null
                                        && a.isAuthenticated()
                                        && !(a
                                                instanceof
                                                org.springframework.security.authentication
                                                        .AnonymousAuthenticationToken)) {
                                    try {
                                        var u = users.byName(a.getName());
                                        var session = q.getSession(false);
                                        Long version =
                                                session == null
                                                        ? null
                                                        : (Long)
                                                                session.getAttribute(
                                                                        "securityVersion");
                                        Long since =
                                                session == null
                                                        ? null
                                                        : (Long)
                                                                session.getAttribute(
                                                                        "authenticatedAt");
                                        if (!u.enabled()
                                                || version == null
                                                || version != u.securityVersion()
                                                || since == null
                                                || Instant.now().toEpochMilli() - since
                                                        > 28_800_000) {
                                            if (session != null) session.invalidate();
                                            SecurityContextHolder.clearContext();
                                            json(s, 401, "SESSION_EXPIRED", "登录已失效，请重新登录");
                                            return;
                                        }
                                        if (u.mustChangePassword()
                                                && !q.getRequestURI().startsWith("/api/v1/auth/")) {
                                            json(s, 403, "PASSWORD_CHANGE_REQUIRED", "首次登录请修改临时密码");
                                            return;
                                        }
                                    } catch (
                                            org.springframework.security.core.userdetails
                                                            .UsernameNotFoundException
                                                    e) {
                                        SecurityContextHolder.clearContext();
                                        json(s, 401, "SESSION_EXPIRED", "登录已失效");
                                        return;
                                    }
                                }
                                chain.doFilter(q, s);
                            }
                        },
                        AnonymousAuthenticationFilter.class);
        return http.build();
    }

    @Bean
    @ConditionalOnProperty(name = "app.role", havingValue = "worker")
    SecurityFilterChain workerSecurity(HttpSecurity http) throws Exception {
        return http.authorizeHttpRequests(
                        a ->
                                a.requestMatchers("/actuator/health/**")
                                        .permitAll()
                                        .anyRequest()
                                        .denyAll())
                .build();
    }

    private static void json(HttpServletResponse s, int status, String code, String message)
            throws IOException {
        s.setStatus(status);
        s.setCharacterEncoding("UTF-8");
        s.setContentType("application/json");
        s.getWriter()
                .write(
                        "{\"code\":\""
                                + code
                                + "\",\"message\":\""
                                + message
                                + "\",\"requestId\":\""
                                + org.contractcompare.common.RequestAudit.requestId()
                                + "\",\"retryable\":"
                                + (status == 429 || status == 503)
                                + "}");
    }
}
