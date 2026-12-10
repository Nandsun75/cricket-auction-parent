package com.cricketauction.common.async;

import com.cricketauction.common.logging.ContextPropagatingTaskDecorator;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/**
 * Executors for background work. {@code bulkUploadExecutor} is bounded (pool and queue sizes come from
 * {@code app.executors.bulk-upload.*}) and propagates the request context into its tasks.
 */
@Configuration(proxyBeanMethods = false)
@EnableAsync
public class ExecutorConfig {

    public static final String BULK_UPLOAD_EXECUTOR = "bulkUploadExecutor";

    @ConfigurationProperties("app.executors.bulk-upload")
    public record BulkUploadExecutorProperties(int corePoolSize, int maxPoolSize, int queueCapacity) {

        public BulkUploadExecutorProperties {
            if (corePoolSize <= 0) {
                corePoolSize = 4;
            }
            if (maxPoolSize < corePoolSize) {
                maxPoolSize = corePoolSize;
            }
            if (queueCapacity <= 0) {
                queueCapacity = 100;
            }
        }
    }

    @Bean(name = BULK_UPLOAD_EXECUTOR)
    ThreadPoolTaskExecutor bulkUploadExecutor(BulkUploadExecutorProperties properties) {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setThreadNamePrefix("bulk-upload-");
        executor.setCorePoolSize(properties.corePoolSize());
        executor.setMaxPoolSize(properties.maxPoolSize());
        executor.setQueueCapacity(properties.queueCapacity());
        executor.setTaskDecorator(new ContextPropagatingTaskDecorator());
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(30);
        return executor;
    }
}
