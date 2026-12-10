package com.cricketauction.common.logging;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;

@Configuration(proxyBeanMethods = false)
class LoggingConfig {

    /** Registered first, so the final_log covers security and everything after it. */
    @Bean
    FilterRegistrationBean<FinalLogFilter> finalLogFilter(@Value("${app.logging.max-body-chars:1000}") int maxBodyChars) {
        FilterRegistrationBean<FinalLogFilter> registration = new FilterRegistrationBean<>(new FinalLogFilter(maxBodyChars));
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
        registration.addUrlPatterns("/api/*");
        return registration;
    }
}
