package com.teamtetra.todoapp.utility;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import lombok.RequiredArgsConstructor;

/**
 * Global web configuration for the application.
 * Implements WebMvcConfigurer to customize Spring MVC behavior.
 */
@Configuration
@RequiredArgsConstructor
public class WebConfig implements WebMvcConfigurer {

    private final AuthInterceptor authInterceptor;

    /**
     * The allowed CORS origin is read from the CORS_ALLOWED_ORIGIN environment variable.
     * This lets us use the same Docker image in different environments without rebuilding:
     *   - Locally:     CORS_ALLOWED_ORIGIN defaults to http://localhost:4200
     *   - On AWS EC2:  set CORS_ALLOWED_ORIGIN=http://<ec2-public-ip>:4200 in docker-compose.yml
     */
    @Value("${cors.allowed-origin:http://localhost:4200}")
    private String allowedOrigin;

    /**
     * Configures Cross-Origin Resource Sharing (CORS) rules for the application.
     * CORS is a browser security feature that blocks requests from one origin
     * (e.g. http://localhost:4200) to a different origin (e.g. http://localhost:8080)
     * unless the server explicitly allows it.
     */
    @Override
    public void addCorsMappings(CorsRegistry registry) {
        registry.addMapping("/**") // Apply CORS rules to all endpoints in the API
                .allowedOrigins(allowedOrigin) // Configured via environment variable
                .allowedMethods("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS") // HTTP methods the frontend can use
                .allowedHeaders("*") // Allow any headers (e.g. Authorization, Content-Type)
                .allowCredentials(true); // Allow cookies/auth headers to be sent with requests
    }

    /**
     * Registers the AuthInterceptor to protect all endpoints except public ones.
     * Any request that doesn't match an excluded path must include a valid JWT
     * in the Authorization header.
     */
    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(authInterceptor)
                .addPathPatterns("/**")          // protect everything by default
                .excludePathPatterns(            // public routes that don't need a token
                        "/register",
                        "/login"
                );
    }
}