package com.faforever.server.interceptor.cdi;

import com.faforever.server.message.service.GameResultsCreate;
import jakarta.annotation.Priority;
import jakarta.interceptor.AroundInvoke;
import jakarta.interceptor.Interceptor;
import jakarta.interceptor.InvocationContext;
import org.jspecify.annotations.Nullable;
import org.slf4j.MDC;

@MDCPopulated
@Priority(0)
@Interceptor
public class MDCInterceptor {

    public static final String GAME_ID = "gameId";

    @AroundInvoke
    Object logInvocation(InvocationContext context) throws Exception {
        @Nullable Object[] parameters = context.getParameters();
        if (parameters.length == 1) {
            switch (parameters[0]) {
                case GameResultsCreate(int gameId, _) -> {
                    MDC.put(GAME_ID, String.valueOf(gameId));
                }
                case null, default -> {}
            }
        }

        try {
            return context.proceed();
        } finally {
            MDC.remove(GAME_ID);
        }
    }

}
