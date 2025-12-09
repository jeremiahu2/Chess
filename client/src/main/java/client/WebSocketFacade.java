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

        this.session.addMessageHandler(new MessageHandler.Whole<String>() {
            @Override
            public void onMessage(String message) {
                ServerMessage serverMsg = gson.fromJson(message, ServerMessage.class);
                if (serverMsg.getServerMessageType() == ServerMessage.ServerMessageType.NOTIFICATION) {
                    NotificationMessage notification = gson.fromJson(message, NotificationMessage.class);
                    notificationHandler.notify(notification);
                } else if (serverMsg.getServerMessageType() == ServerMessage.ServerMessageType.LOAD_GAME) {
                    LoadGameMessage load = gson.fromJson(message, LoadGameMessage.class);
                    gameUpdateHandler.onLoadGame(load);
                } else if (serverMsg.getServerMessageType() == ServerMessage.ServerMessageType.ERROR) {
                    ErrorMessage err = gson.fromJson(message, ErrorMessage.class);
                    System.out.println("Error from server: " + err.getErrorMessage());
                }
            }
        });
    }

    @Override
    public void onOpen(Session session, EndpointConfig endpointConfig) {
        this.session = session;
    }

    private void send(Object cmd) throws IOException {
        session.getBasicRemote().sendText(gson.toJson(cmd));
    }

    public void connect(String authToken, int gameID) throws IOException {
        this.authToken = authToken;
        this.gameID = gameID;
        send(new ConnectCommand(authToken, gameID));
    }

    public void makeMove(ChessMove move) throws IOException {
        send(new MakeMoveCommand(authToken, gameID, move));
    }

    public void resign() throws IOException {
        send(new ResignCommand(authToken, gameID));
    }

    public void leave() throws IOException {
        send(new LeaveCommand(authToken, gameID));
    }
}
