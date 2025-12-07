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
import websocket.commands.*;
import chess.ChessGame;
import websocket.messages.*;
import chess.ChessMove;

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

    @OnOpen
    public void onOpen(Session session) {
    }

    @OnMessage
    public void onMessage(Session session, String messageJson) {
        UserGameCommand baseCmd = gson.fromJson(messageJson, UserGameCommand.class);
        try {
            switch (baseCmd.getCommandType()) {
                case CONNECT -> handleConnect(session, baseCmd);
                case MAKE_MOVE -> handleMakeMove(session, gson.fromJson(messageJson, MakeMoveCommand.class));
                case LEAVE -> handleLeave(session, baseCmd);
                case RESIGN -> handleResign(session, baseCmd);
                default -> sendError(session, "Unknown command type");
            }
        } catch (Exception e) {
            sendError(session, "Error processing command: " + e.getMessage());
        }
    }

    @OnClose
    public void onClose(Session session) {
        sessionUsers.remove(session);
        sessionGames.remove(session);
        for (var entry : gameSessions.entrySet()) {
            entry.getValue().remove(session);
        }
    }

    private void handleConnect(Session session, UserGameCommand cmd) throws IOException {
        UserData user = new UserData("Player" + session.getId(), "dummy", "dummy@example.com");
        GameData game = sessionGames.get(session);
        if (game == null) {
            game = gameLookupService.getGame(cmd.getGameID());
            if (game == null) {
                game = new GameData(cmd.getGameID(), null, null, "Game" + cmd.getGameID(), new ChessGame());
            }
        }
        String assignedColor = "WHITE";
        if (game.whiteUsername() == null) {
            game = new GameData(game.gameID(), user.username(), game.blackUsername(), game.gameName(), game.game());
        } else if (game.blackUsername() == null) {
            game = new GameData(game.gameID(), game.whiteUsername(), user.username(), game.gameName(), game.game());
            assignedColor = "BLACK";
        }
        sessionUsers.put(session, user);
        sessionGames.put(session, game);
        gameSessions.computeIfAbsent(cmd.getGameID(), k -> new ConcurrentHashMap<>()).put(session, new WebSocketSessionWrapper(session, user, assignedColor));
        sendLoadGame(session, game);
        broadcastNotification(cmd.getGameID(), session, user.username() + " joined the game as " + assignedColor);
    }

    private void handleMakeMove(Session session, MakeMoveCommand cmd) throws IOException {
        GameData game = sessionGames.get(session);
        if (game == null || game.game() == null) {
            sendError(session, "Invalid game");
            return;
        }
        try {
            ChessMove move = cmd.getMove();
            var valid = game.game().validMoves(move.getStartPosition());
            if (valid == null || !valid.contains(move)) {
                sendError(session, "Invalid move");
                return;
            }
            game.game().makeMove(move);
            WebSocketSessionWrapper wrapper = gameSessions.get(cmd.getGameID()).get(session);
            ChessGame.TeamColor teamColor = wrapper.color.equals("WHITE") ? ChessGame.TeamColor.WHITE : ChessGame.TeamColor.BLACK;
            String msgText = wrapper.user.username() + " made a move: " + move;
            if (game.game().isInCheck(teamColor)) {
                msgText += " (check!)";
            }
            if (game.game().isInCheckmate(teamColor)) {
                msgText += " (checkmate!)";
            }
            broadcastLoadGame(cmd.getGameID(), game);
            broadcastNotification(cmd.getGameID(), null, msgText);
        } catch (Exception e) {
            sendError(session, "Illegal move: " + e.getMessage());
        }
    }

    private void handleLeave(Session session, UserGameCommand cmd) {
        GameData game = sessionGames.get(session);
        if (game != null) {
            broadcastNotification(cmd.getGameID(), session, sessionUsers.get(session).username() + " left the game");
            removeSession(cmd.getGameID(), session);
        }
        sessionUsers.remove(session);
        sessionGames.remove(session);
    }

    private void handleResign(Session session, UserGameCommand cmd) {
        GameData game = sessionGames.get(session);
        if (game != null) {
            broadcastNotification(cmd.getGameID(), null, sessionUsers.get(session).username() + " resigned.");
            removeSession(cmd.getGameID(), session);
        }
        sessionUsers.remove(session);
        sessionGames.remove(session);
    }

    private void removeSession(int gameID, Session session) {
        Map<Session, WebSocketSessionWrapper> sessions = gameSessions.get(gameID);
        if (sessions != null) sessions.remove(session);
    }

    private void sendLoadGame(Session session, GameData game) {
        LoadGameMessage msg = new LoadGameMessage(game);
        sendMessage(session, msg);
    }

    private void broadcastLoadGame(int gameID, GameData game) {
        LoadGameMessage msg = new LoadGameMessage(game);
        broadcast(gameID, msg);
    }

    private void broadcastNotification(int gameID, Session excludeSession, String notification) {
        NotificationMessage msg = new NotificationMessage(notification);
        Map<Session, WebSocketSessionWrapper> sessions = gameSessions.get(gameID);
        if (sessions == null) {
            return;
        }
        for (Session s : sessions.keySet()) {
            if (!s.equals(excludeSession)) {
                sendMessage(s, msg);
            }
        }
    }

    private void sendError(Session session, String error) {
        ErrorMessage msg = new ErrorMessage(error);
        sendMessage(session, msg);
    }

    private void sendMessage(Session session, ServerMessage msg) {
        try {
            session.getBasicRemote().sendText(gson.toJson(msg));
        } catch (IOException e) {
            System.err.println("Failed to send message to session " + session.getId() + ": " + e.getMessage());
        }
    }

    private void broadcast(int gameID, ServerMessage msg) {
        Map<Session, WebSocketSessionWrapper> session = gameSessions.get(gameID);
        if (session == null) {
            return;
        }
        session.keySet().forEach(s -> sendMessage(s, msg));
    }

    private static class WebSocketSessionWrapper {
        final Session session;
        final UserData user;
        final String color;

        WebSocketSessionWrapper(Session session, UserData user, String color) {
            this.session = session;
            this.user = user;
            this.color = color;
        }
    }
}