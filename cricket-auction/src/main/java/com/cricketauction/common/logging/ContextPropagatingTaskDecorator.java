package com.cricketauction.common.logging;

import java.util.Map;
import org.slf4j.MDC;
import org.springframework.core.task.TaskDecorator;

/**
 * Carries the MDC (requestId, ...) and the request's {@link RequestLogContext} into executor tasks,
 * so that work done on other threads appears in the same {@code final_log} and log lines.
 */
public class ContextPropagatingTaskDecorator implements TaskDecorator {

    @Override
    public Runnable decorate(Runnable task) {
        Map<String, String> mdc = MDC.getCopyOfContextMap();
        RequestLogContext context = FinalLog.current();
        return () -> {
            Map<String, String> previousMdc = MDC.getCopyOfContextMap();
            RequestLogContext previousContext = FinalLog.current();
            try {
                if (mdc != null) {
                    MDC.setContextMap(mdc);
                }
                FinalLog.bind(context);
                task.run();
            } finally {
                if (previousMdc != null) {
                    MDC.setContextMap(previousMdc);
                } else {
                    MDC.clear();
                }
                FinalLog.bind(previousContext);
            }
        };
    }
}
