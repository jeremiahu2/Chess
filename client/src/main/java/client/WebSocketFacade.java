package client;

import com.google.gson.Gson;
import jakarta.websocket.*;
import websocket.commands.*;
import websocket.messages.*;
import chess.ChessMove;
import java.io.IOException;
import java.net.URI;

public class WebSocketFacade extends Endpoint {

    private Session session;
    private final NotificationHandler notificationHandler;
    private final GameUpdateHandler gameUpdateHandler;
    private final Gson gson = new Gson();
    private String authToken;
    private int gameID;

    public interface GameUpdateHandler {
        void onLoadGame(LoadGameMessage msg);
    }

    public WebSocketFacade(String serverUrl,
                           NotificationHandler notificationHandler,
                           GameUpdateHandler gameUpdateHandler) throws Exception {
        this.notificationHandler = notificationHandler;
        this.gameUpdateHandler = gameUpdateHandler;

        String wsUrl = serverUrl.replace("http", "ws") + "/ws";
        URI socketURI = new URI(wsUrl);

        WebSocketContainer container = ContainerProvider.getWebSocketContainer();
        this.session = container.connectToServer(this, socketURI);
    }
}
