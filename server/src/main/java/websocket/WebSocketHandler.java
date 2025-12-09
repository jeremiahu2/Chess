package websocket;

import com.google.gson.Gson;
import io.javalin.Javalin;
import io.javalin.websocket.WsContext;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import model.UserData;
import model.GameData;
import dataaccess.DataAccess;
import dataaccess.DatabaseDataAccess;
import dataaccess.AuthTokenService;
import service.GameLookupService;
import websocket.commands.*;
import websocket.messages.*;
import chess.ChessGame;
import chess.ChessMove;

public class WebSocketHandler {

    private static final Gson GSON = new Gson();
    private static final Map<Integer, Map<WsContext, WebSocketSessionWrapper>> GAME_SESSIONS = new ConcurrentHashMap<>();
    private static final Map<WsContext, UserData> SESSION_USERS = new ConcurrentHashMap<>();
    private static final Map<WsContext, GameData> SESSION_GAMES = new ConcurrentHashMap<>();
    private static final DataAccess DAO = new DatabaseDataAccess();
    private static final GameLookupService GAME_LOOKUP_SERVICE = new GameLookupService(DAO);
    private static final AuthTokenService AUTH_TOKEN_SERVICE = new AuthTokenService(new dataaccess.AuthTokenDAO());
    private static final Map<Integer, Boolean> RESIGNED_GAMES = new ConcurrentHashMap<>();

    public static void register(Javalin app) {
        app.ws("/ws", ws -> {
            ws.onMessage(ctx -> {
                UserGameCommand baseCmd = GSON.fromJson(ctx.message(), UserGameCommand.class);
                try {
                    switch (baseCmd.getCommandType()) {
                        case CONNECT -> handleConnect(ctx, baseCmd);
                        case MAKE_MOVE -> handleMakeMove(ctx, GSON.fromJson(ctx.message(), MakeMoveCommand.class));
                        case LEAVE -> handleLeave(ctx);
                        case RESIGN -> handleResign(ctx);
                        default -> sendError(ctx, "error: unknown command");
                    }
                } catch (Exception e) {
                    sendError(ctx, "error: " + e.getMessage());
                }
            });
            ws.onClose(ctx -> {
                SESSION_USERS.remove(ctx);
                SESSION_GAMES.remove(ctx);
                GAME_SESSIONS.values().forEach(map -> map.remove(ctx));
            });
        });
    }

    private static void handleConnect(WsContext ctx, UserGameCommand cmd) {
        if (cmd.getAuthToken() == null || cmd.getAuthToken().isEmpty()) {
            sendError(ctx, "error: missing auth token");
            return;
        }
        String username;
        try {
            username = AUTH_TOKEN_SERVICE.validateToken(cmd.getAuthToken());
        } catch (Exception e) {
            sendError(ctx, "error: invalid auth token");
            return;
        }
        UserData user;
        try {
            var opt = DAO.getUser(username);
            if (opt == null || opt.isEmpty()) {
                sendError(ctx, "error: user not found");
                return;
            }
            user = opt.get();
        } catch (Exception e) {
            sendError(ctx, "error: data access failure");
            return;
        }
        if (cmd.getGameID() == null) {
            sendError(ctx, "error: missing game id");
            return;
        }
        GameData game = GAME_LOOKUP_SERVICE.getGame(cmd.getGameID());
        if (game == null) {
            sendError(ctx, "error: game not found");
            return;
        }
        String role = "OBSERVER";
        if (username.equals(game.whiteUsername())) {
            role = "WHITE";
        } else if (username.equals(game.blackUsername())) {
            role = "BLACK";
        }
        SESSION_USERS.put(ctx, user);
        SESSION_GAMES.put(ctx, game);
        GAME_SESSIONS.computeIfAbsent(game.gameID(), k -> new ConcurrentHashMap<>())
                .put(ctx, new WebSocketSessionWrapper(ctx, user, role));
        sendLoadGame(ctx, game);
        broadcastNotification(game.gameID(), ctx, username + " connected as " + role.toLowerCase());
    }

    private static void handleMakeMove(WsContext ctx, MakeMoveCommand cmd) {
        String token = cmd.getAuthToken();
        if (token == null) {
            sendError(ctx, "error: invalid auth token");
            return;
        }
        String username;
        try {
            username = AUTH_TOKEN_SERVICE.validateToken(token);
        } catch (Exception e) {
            sendError(ctx, "error: invalid auth token");
            return;
        }
        UserData user = SESSION_USERS.get(ctx);
        GameData sessionGame = SESSION_GAMES.get(ctx);
        if (user == null || sessionGame == null || !user.username().equals(username)) {
            sendError(ctx, "error: invalid auth token");
            return;
        }
        GameData game = GAME_LOOKUP_SERVICE.getGame(sessionGame.gameID());
        if (game == null) {
            sendError(ctx, "error: game not found");
            return;
        }
        SESSION_GAMES.put(ctx, game);
        Map<WsContext, WebSocketSessionWrapper> sessionsForGame = GAME_SESSIONS.get(game.gameID());
        WebSocketSessionWrapper wrapper = sessionsForGame == null ? null : sessionsForGame.get(ctx);
        if (wrapper == null || wrapper.color.equals("OBSERVER")) {
            sendError(ctx, "error: observers cannot move");
            return;
        }
        ChessGame.TeamColor mover = wrapper.color.equals("WHITE") ? ChessGame.TeamColor.WHITE : ChessGame.TeamColor.BLACK;
        if (game.game().getTeamTurn() != mover) {
            sendError(ctx, "error: not your turn");
            return;
        }
        ChessMove move = cmd.getMove();
        var validMoves = game.game().validMoves(move.getStartPosition());
        if (validMoves == null || !validMoves.contains(move)) {
            sendError(ctx, "error: invalid move");
            return;
        }
        if (RESIGNED_GAMES.getOrDefault(game.gameID(), false)) {
            sendError(ctx, "error: game is over");
            return;
        }
        if (game.game().isInCheckmate(ChessGame.TeamColor.WHITE) ||
                game.game().isInCheckmate(ChessGame.TeamColor.BLACK)) {
            sendLoadGame(ctx, game);
            return;
        }
        try {
            game.game().makeMove(move);
        } catch (Exception e) {
            sendError(ctx, "error: illegal move");
            return;
        }
        try {
            DAO.updateGame(game);
        } catch (Exception e) {
            sendError(ctx, "error: failed to save game");
            return;
        }
        Map<WsContext, WebSocketSessionWrapper> map = GAME_SESSIONS.get(game.gameID());
        if (map != null) {
            for (WsContext sctx : map.keySet()) {
                SESSION_GAMES.put(sctx, game);
            }
        }
        String msg = user.username() + " made a move: " + move;
        ChessGame.TeamColor opponent = mover == ChessGame.TeamColor.WHITE ? ChessGame.TeamColor.BLACK : ChessGame.TeamColor.WHITE;
        if (game.game().isInCheck(opponent)) {
            msg += " (check)";
        }
        if (game.game().isInCheckmate(opponent)) {
            msg += " (checkmate)";
        }
        sendLoadGame(ctx, game);
        broadcastLoadGameExcept(game.gameID(), game, ctx);
        broadcastNotification(game.gameID(), ctx, msg);
    }

    private static void handleLeave(WsContext ctx) {
        SessionInfo info = getSessionInfo(ctx);
        if (info == null) {
            return;
        }
        SESSION_USERS.remove(ctx);
        SESSION_GAMES.remove(ctx);
        Map<WsContext, WebSocketSessionWrapper> sessions =
                GAME_SESSIONS.get(info.game.gameID());
        if (sessions != null) {
            sessions.remove(ctx);
        }
        GameData game = info.game;
        if (info.username.equals(game.whiteUsername())) {
            game = new GameData(
                    game.gameID(),
                    null,
                    game.blackUsername(),
                    game.gameName(),
                    game.game()
            );
        } else if (info.username.equals(game.blackUsername())) {
            game = new GameData(
                    game.gameID(),
                    game.whiteUsername(),
                    null,
                    game.gameName(),
                    game.game()
            );
        }
        try {
            DAO.updateGame(game);
        } catch (Exception ignored) {}
        broadcastNotification(game.gameID(), null, info.username + " left the game");
    }

    private static void handleResign(WsContext ctx) {
        SessionInfo info = getSessionInfo(ctx);
        if (info == null) {
            return;
        }
        if (!info.username.equals(info.white) && !info.username.equals(info.black)) {
            sendError(ctx, "error: observers cannot resign");
            return;
        }
        GameData game = info.game;
        if (RESIGNED_GAMES.getOrDefault(game.gameID(), false)) {
            sendError(ctx, "error: game is already over");
            return;
        }
        RESIGNED_GAMES.put(game.gameID(), true);
        broadcastNotification(game.gameID(), null, info.username + " resigned");
        try {
            DAO.updateGame(game);
        } catch (Exception ignored) {}
    }

    private record SessionInfo(GameData game, UserData user, String white, String black, String username) {}

    private static SessionInfo getSessionInfo(WsContext ctx) {
        GameData game = SESSION_GAMES.get(ctx);
        UserData user = SESSION_USERS.get(ctx);
        if (game == null || user == null) {
            sendError(ctx, "error: invalid session");
            return null;
        }
        return new SessionInfo(game, user, game.whiteUsername(), game.blackUsername(), user.username());
    }

    private static void sendLoadGame(WsContext ctx, GameData game) {
        ctx.send(GSON.toJson(new LoadGameMessage(game)));
    }

    private static void broadcastLoadGameExcept(int gameID, GameData game, WsContext exclude) {
        Map<WsContext, WebSocketSessionWrapper> sessions = GAME_SESSIONS.get(gameID);
        if (sessions == null) {
            return;
        }
        for (WsContext ctx : sessions.keySet()) {
            if (ctx.equals(exclude)) {
                continue;
            }
            ctx.send(GSON.toJson(new LoadGameMessage(game)));
        }
    }

    private static void broadcastNotification(int gameID, WsContext exclude, String text) {
        Map<WsContext, WebSocketSessionWrapper> sessions = GAME_SESSIONS.get(gameID);
        if (sessions == null) {
            return;
        }
        for (WsContext ctx : sessions.keySet()) {
            if (exclude != null && ctx.equals(exclude)) {
                continue;
            }
            ctx.send(GSON.toJson(new NotificationMessage(text)));
        }
    }

    private static void sendError(WsContext ctx, String err) {
        ctx.send(GSON.toJson(new ErrorMessage(err)));
    }

    private static void broadcast(int gameID, ServerMessage msg) {
        Map<WsContext, WebSocketSessionWrapper> sessions = GAME_SESSIONS.get(gameID);
        if (sessions == null) {
            return;
        }
        sessions.keySet().forEach(ctx -> ctx.send(GSON.toJson(msg)));
    }

    private static class WebSocketSessionWrapper {
        final WsContext ctx;
        final UserData user;
        final String color;

        WebSocketSessionWrapper(WsContext ctx, UserData user, String color) {
            this.ctx = ctx;
            this.user = user;
            this.color = color;
        }
    }
}
