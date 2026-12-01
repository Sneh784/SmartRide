package com.smartride.backend.config;

import com.smartride.backend.controller.TrackingController;
import com.smartride.backend.security.JwtAuthenticationFilter;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.EventListener;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.config.ChannelRegistration;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.socket.config.annotation.*;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;

@Configuration
@EnableWebSocketMessageBroker
@EnableScheduling
public class TrackingSocketConfig implements WebSocketMessageBrokerConfigurer {
    private static final String PREFIX = "/topic/tracking/";
    private final JwtAuthenticationFilter jwt;
    private final ObjectProvider<TrackingController> tracking;
    private final String[] origins;
    private final Map<String, String> tokens = new ConcurrentHashMap<>();

    public TrackingSocketConfig(JwtAuthenticationFilter jwt, ObjectProvider<TrackingController> tracking,
            @Value("${tracking.allowed-origins:http://localhost:[*],http://127.0.0.1:[*]}") String origins) {
        this.jwt = jwt;
        this.tracking = tracking;
        this.origins = origins.split("\\s*,\\s*");
    }

    @Override
    public void registerStompEndpoints(StompEndpointRegistry registry) {
        registry.addEndpoint("/api/v1/tracking/socket").setAllowedOriginPatterns(origins);
    }

    @Override
    public void configureMessageBroker(MessageBrokerRegistry registry) {
        registry.enableSimpleBroker("/topic");
    }

    @Override
    public void configureClientInboundChannel(ChannelRegistration registration) {
        registration.interceptors(new ChannelInterceptor() {
            @Override
            public Message<?> preSend(Message<?> message, MessageChannel channel) {
                var headers = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
                if (headers == null || headers.getCommand() == null) return message;
                switch (headers.getCommand()) {
                    case CONNECT, STOMP -> {
                        String bearer = headers.getFirstNativeHeader("Authorization");
                        if (bearer == null || !bearer.startsWith("Bearer ")) throw denied();
                        String token = bearer.substring(7);
                        var auth = jwt.authenticate(token);
                        if (auth == null) throw denied();
                        headers.setUser(auth);
                        headers.removeNativeHeader("Authorization");
                        tokens.put(headers.getSessionId(), token);
                    }
                    case SUBSCRIBE -> {
                        if (!allowed(headers.getSessionId(), headers.getDestination())) throw denied();
                    }
                    case DISCONNECT, UNSUBSCRIBE -> { }
                    default -> throw denied();
                }
                return message;
            }
        });
    }

    @Override
    public void configureClientOutboundChannel(ChannelRegistration registration) {
        registration.interceptors(new ChannelInterceptor() {
            @Override
            public Message<?> preSend(Message<?> message, MessageChannel channel) {
                var headers = StompHeaderAccessor.wrap(message);
                String destination = headers.getDestination();
                if (destination != null && destination.startsWith(PREFIX)
                        && !allowed(headers.getSessionId(), destination)) return null;
                return message;
            }
        });
    }

    @EventListener
    public void disconnect(SessionDisconnectEvent event) {
        tokens.remove(event.getSessionId());
    }

    private boolean allowed(String sessionId, String destination) {
        if (sessionId == null || destination == null || !destination.startsWith(PREFIX)) return false;
        String token = tokens.get(sessionId);
        if (token == null) return false;
        try {
            var auth = jwt.authenticate(token);
            if (auth == null) return false;
            tracking.getObject().current(auth, Long.parseLong(destination.substring(PREFIX.length())));
            return true;
        } catch (io.jsonwebtoken.JwtException | IllegalArgumentException |
                 org.springframework.web.server.ResponseStatusException ignored) {
            return false;
        }
    }

    private static AccessDeniedException denied() {
        return new AccessDeniedException("Tracking subscription is unavailable");
    }
}
