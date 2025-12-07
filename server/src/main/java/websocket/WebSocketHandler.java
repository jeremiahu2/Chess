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
import dataaccess.DatabaseDataAccess;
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
    private static final DataAccess dao = new DatabaseDataAccess();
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
        try {
            if (cmd == null || cmd.getAuthToken() == null || cmd.getAuthToken().isEmpty()) {
                sendError(session, "error: missing auth token");
                return;
            }
            var authOpt = dao.getAuth(cmd.getAuthToken());
            if (authOpt == null || authOpt.isEmpty()) {
                sendError(session, "error: invalid auth token");
                return;
            }
            String username = authOpt.get().username();
            var userOpt = dao.getUser(username);
            if (userOpt == null || userOpt.isEmpty()) {
                sendError(session, "error: user not found");
                return;
            }
            UserData user = userOpt.get();
            if (cmd.getGameID() == null) {
                sendError(session, "error: missing gameID");
                return;
            }
            int gameId = cmd.getGameID();
            GameData game = gameLookupService.getGame(gameId);
            if (game == null) {
                sendError(session, "error: game not found");
                return;
            }
            String role = "OBSERVER";
            if (username.equals(game.whiteUsername())) {
                role = "WHITE";
            } else if (username.equals(game.blackUsername())) {
                role = "BLACK";
            }
            sessionUsers.put(session, user);
            sessionGames.put(session, game);
            gameSessions
                    .computeIfAbsent(gameId, k -> new ConcurrentHashMap<>())
                    .put(session, new WebSocketSessionWrapper(session, user, role));
            sendLoadGame(session, game);
            broadcastNotification(
                    gameId,
                    session,
                    user.username() + " connected as " + (role.equals("OBSERVER") ? "observer" : role.toLowerCase())
            );
        } catch (Exception e) {
            sendError(session, "error: " + e.getMessage());
        }
    }

    private void handleMakeMove(Session session, MakeMoveCommand cmd) throws IOException {
        GameData game = sessionGames.get(session);
        if (game == null || game.game() == null) {
            sendError(session, "error: not in a game");
            return;
        }
        WebSocketSessionWrapper wrapper =
                gameSessions.get(cmd.getGameID()).get(session);
        if (wrapper == null) {
            sendError(session, "error: session not registered");
            return;
        }
        if (wrapper.color.equals("OBSERVER")) {
            sendError(session, "error: observers cannot make moves");
            return;
        }
        ChessGame.TeamColor moverColor =
                wrapper.color.equals("WHITE") ? ChessGame.TeamColor.WHITE : ChessGame.TeamColor.BLACK;
        if (game.game().getTeamTurn() != moverColor) {
            sendError(session, "error: not your turn");
            return;
        }
        ChessMove move = cmd.getMove();
        var valid = game.game().validMoves(move.getStartPosition());
        if (valid == null || !valid.contains(move)) {
            sendError(session, "error: invalid move");
            return;
        }
        try {
            game.game().makeMove(move);
            dao.updateGame(game);
            ChessGame.TeamColor opponent =
                    moverColor == ChessGame.TeamColor.WHITE
                            ? ChessGame.TeamColor.BLACK
                            : ChessGame.TeamColor.WHITE;
            String msg = wrapper.user.username() + " made a move: " + move;
            if (game.game().isInCheck(opponent)) msg += " (check!)";
            if (game.game().isInCheckmate(opponent)) msg += " (checkmate!)";
            broadcastLoadGame(cmd.getGameID(), game);
            broadcastNotification(cmd.getGameID(), null, msg);
        } catch (Exception e) {
            sendError(session, "error: illegal move");
        }
    }

    private void handleLeave(Session session, UserGameCommand cmd) {
        SessionInfo leavinfo = getSessionInfo(session);
        if (leavinfo == null) return;
        GameData oldGame = leavinfo.game();
        UserData user = leavinfo.user();
        String white = leavinfo.white();
        String black = leavinfo.black();
        String username = leavinfo.username();
        boolean isPlayer = username.equals(white) || username.equals(black);
        GameData newGame = oldGame;
        if (username.equals(white)) {
            newGame = new GameData(oldGame.gameID(), null, black, oldGame.gameName(), oldGame.game());
        } else if (username.equals(black)) {
            newGame = new GameData(oldGame.gameID(), white, null, oldGame.gameName(), oldGame.game());
        }
        if (isPlayer) {
            try {
                dao.updateGame(newGame);
            } catch (Exception e) {
                sendError(session, "Failed to update game: " + e.getMessage());
                return;
            }
        }
        sessionGames.remove(session);
        sessionUsers.remove(session);
        removeSession(newGame.gameID(), session);
        String msg = isPlayer ? username + " left the game" : username + " left (observer)";
        broadcastNotification(newGame.gameID(), session, msg);
    }

    private void handleResign(Session session, UserGameCommand cmd) {
        SessionInfo resinfo = getSessionInfo(session);
        if (resinfo == null) return;
        GameData oldGame = resinfo.game();
        UserData user = resinfo.user();
        String white = resinfo.white();
        String black = resinfo.black();
        String username = resinfo.username();
        if (!username.equals(white) && !username.equals(black)) {
            sendError(session, "Only players can resign");
            return;
        }
        GameData newGame;
        if (username.equals(white)) {
            newGame = new GameData(oldGame.gameID(), null, black, oldGame.gameName(), oldGame.game());
        } else {
            newGame = new GameData(oldGame.gameID(), white, null, oldGame.gameName(), oldGame.game());
        }
        try {
            dao.updateGame(newGame);
        } catch (Exception e) {
            sendError(session, "Failed to update game: " + e.getMessage());
            return;
        }
        sessionGames.put(session, newGame);
        broadcastNotification(newGame.gameID(), null, username + " resigned.");
    }

    private record SessionInfo(GameData game, UserData user, String white, String black, String username) {}

    private SessionInfo getSessionInfo(Session session) {
        GameData oldGame = sessionGames.get(session);
        if (oldGame == null) {
            sendError(session, "Invalid game");
            return null;
        }
        UserData user = sessionUsers.get(session);
        if (user == null) {
            sendError(session, "Unknown user");
            return null;
        }
        return new SessionInfo(oldGame, user, oldGame.whiteUsername(), oldGame.blackUsername(), user.username());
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