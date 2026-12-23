package com.faforever.server.interceptor.cdi;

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

    public static final String COMMAND = "command";
    public static final String REQUEST_ID = "requestId";
    public static final String PLAYER_ID = "playerId";
    public static final String SESSION_ID = "sessionId";
    public static final String GAME_ID = "gameId";

    @AroundInvoke
    Object logInvocation(InvocationContext context) throws Exception {
        boolean hasMessage = false;
        boolean hasSession = false;

        @Nullable Object[] parameters = context.getParameters();
        if (parameters.length == 1) {
            switch (parameters[0]) {
                case null, default -> {}
            }
        }

        try {
            return context.proceed();
        } finally {
            if (hasSession) {
                MDC.remove(SESSION_ID);
                MDC.remove(PLAYER_ID);
            }
            if (hasMessage) {
                MDC.remove(COMMAND);
                MDC.remove(REQUEST_ID);
            }
        }
    }

}
