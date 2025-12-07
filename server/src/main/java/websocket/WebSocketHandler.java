package websocket;

import jakarta.websocket.server.ServerEndpoint;
import com.google.gson.Gson;
import jakarta.websocket.*;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.io.IOException;
import model.UserData;
import model.GameData;
import dataaccess.DataAccess;
import dataaccess.InMemoryDataAccess;
import service.GameService;
import service.UserService;
import service.GameLookupService;

@ServerEndpoint("/ws")
public class WebSocketHandler {
    private static final Gson gson = new Gson();
    private static final Map<Integer, Map<Session, WebSocketSessionWrapper>> gameSessions = new ConcurrentHashMap<>();
    private static final Map<Session, UserData> sessionUsers = new ConcurrentHashMap<>();
    private static final Map<Session, GameData> sessionGames = new ConcurrentHashMap<>();
    private static final DataAccess dao = new InMemoryDataAccess();
    private static final UserService userService = new UserService(dao);
    private static final GameService gameService = new GameService(dao);
    private static final GameLookupService gameLookupService = new GameLookupService(dao);
}
