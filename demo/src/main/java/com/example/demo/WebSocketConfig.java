package com.example.demo;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

@Configuration
@EnableWebSocket
public class WebSocketConfig implements WebSocketConfigurer {

    private final GameHandler gameHandler;

    public WebSocketConfig(GameHandler gameHandler) {
        this.gameHandler = gameHandler;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        //registry.addHandler(gameHandler, "/game-room")
        registry.addHandler(gameHandler, "/ws")
                .setAllowedOrigins("*"); // 🌟 핵심: 이 한 줄을 꼭 추가해야 외부(ngrok)에서 접속 가능합니다!
    }
}
