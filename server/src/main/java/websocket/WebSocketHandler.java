package websocket;

import jakarta.websocket.server.ServerEndpoint;
import com.google.gson.Gson;
import jakarta.websocket.*;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.io.IOException;

import java.util.concurrent.ConcurrentHashMap;

@ServerEndpoint("/ws")
public class WebSocketHandler {
    private static final Gson gson = new Gson();
    private static final Map<Integer, Map<Session, WebSocketSessionWrapper>> gameSessions = new ConcurrentHashMap<>();
}
