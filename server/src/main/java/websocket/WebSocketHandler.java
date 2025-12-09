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

    private static final Gson gson = new Gson();
    private static final Map<Integer, Map<WsContext, WebSocketSessionWrapper>> gameSessions = new ConcurrentHashMap<>();
    private static final Map<WsContext, UserData> sessionUsers = new ConcurrentHashMap<>();
    private static final Map<WsContext, GameData> sessionGames = new ConcurrentHashMap<>();
    private static final DataAccess dao = new DatabaseDataAccess();
    private static final GameLookupService gameLookupService = new GameLookupService(dao);
    private static final AuthTokenService authTokenService = new AuthTokenService(new dataaccess.AuthTokenDAO());
    private static final Map<Integer, Boolean> resignedGames = new ConcurrentHashMap<>();

    public static void register(Javalin app) {
        app.ws("/ws", ws -> {
            ws.onMessage(ctx -> {
                UserGameCommand baseCmd = gson.fromJson(ctx.message(), UserGameCommand.class);
                try {
                    switch (baseCmd.getCommandType()) {
                        case CONNECT -> handleConnect(ctx, baseCmd);
                        case MAKE_MOVE -> handleMakeMove(ctx, gson.fromJson(ctx.message(), MakeMoveCommand.class));
                        case LEAVE -> handleLeave(ctx);
                        case RESIGN -> handleResign(ctx);
                        default -> sendError(ctx, "error: unknown command");
                    }
                } catch (Exception e) {
                    sendError(ctx, "error: " + e.getMessage());
                }
            });
            ws.onClose(ctx -> {
                sessionUsers.remove(ctx);
                sessionGames.remove(ctx);
                gameSessions.values().forEach(map -> map.remove(ctx));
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
            username = authTokenService.validateToken(cmd.getAuthToken());
        } catch (Exception e) {
            sendError(ctx, "error: invalid auth token");
            return;
        }
        UserData user;
        try {
            var opt = dao.getUser(username);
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
        GameData game = gameLookupService.getGame(cmd.getGameID());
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
        sessionUsers.put(ctx, user);
        sessionGames.put(ctx, game);
        gameSessions.computeIfAbsent(game.gameID(), k -> new ConcurrentHashMap<>())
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
            username = authTokenService.validateToken(token);
        } catch (Exception e) {
            sendError(ctx, "error: invalid auth token");
            return;
        }
        UserData user = sessionUsers.get(ctx);
        GameData sessionGame = sessionGames.get(ctx);
        if (user == null || sessionGame == null || !user.username().equals(username)) {
            sendError(ctx, "error: invalid auth token");
            return;
        }
        GameData game = gameLookupService.getGame(sessionGame.gameID());
        if (game == null) {
            sendError(ctx, "error: game not found");
            return;
        }
        sessionGames.put(ctx, game);
        Map<WsContext, WebSocketSessionWrapper> sessionsForGame = gameSessions.get(game.gameID());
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
        if (resignedGames.getOrDefault(game.gameID(), false)) {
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
            dao.updateGame(game);
        } catch (Exception e) {
            sendError(ctx, "error: failed to save game");
            return;
        }
        Map<WsContext, WebSocketSessionWrapper> map = gameSessions.get(game.gameID());
        if (map != null) {
            for (WsContext sctx : map.keySet()) {
                sessionGames.put(sctx, game);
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
        sessionUsers.remove(ctx);
        sessionGames.remove(ctx);
        Map<WsContext, WebSocketSessionWrapper> sessions =
                gameSessions.get(info.game.gameID());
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
            dao.updateGame(game);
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
        if (resignedGames.getOrDefault(game.gameID(), false)) {
            sendError(ctx, "error: game is already over");
            return;
        }
        resignedGames.put(game.gameID(), true);
        broadcastNotification(game.gameID(), null, info.username + " resigned");
        try {
            dao.updateGame(game);
        } catch (Exception ignored) {}
    }

    private record SessionInfo(GameData game, UserData user, String white, String black, String username) {}

    private static SessionInfo getSessionInfo(WsContext ctx) {
        GameData game = sessionGames.get(ctx);
        UserData user = sessionUsers.get(ctx);
        if (game == null || user == null) {
            sendError(ctx, "error: invalid session");
            return null;
        }
        return new SessionInfo(game, user, game.whiteUsername(), game.blackUsername(), user.username());
    }

    private static void sendLoadGame(WsContext ctx, GameData game) {
        ctx.send(gson.toJson(new LoadGameMessage(game)));
    }

    private static void broadcastLoadGame(int gameID, GameData game) {
        broadcast(gameID, new LoadGameMessage(game));
    }
    private static void broadcastLoadGameExcept(int gameID, GameData game, WsContext exclude) {
        Map<WsContext, WebSocketSessionWrapper> sessions = gameSessions.get(gameID);
        if (sessions == null) {
            return;
        }
        for (WsContext ctx : sessions.keySet()) {
            if (ctx.equals(exclude)) {
                continue;
            }
            ctx.send(gson.toJson(new LoadGameMessage(game)));
        }
    }

    private static void broadcastNotification(int gameID, WsContext exclude, String text) {
        Map<WsContext, WebSocketSessionWrapper> sessions = gameSessions.get(gameID);
        if (sessions == null) {
            return;
        }
        for (WsContext ctx : sessions.keySet()) {
            if (exclude != null && ctx.equals(exclude)) {
                continue;
            }
            ctx.send(gson.toJson(new NotificationMessage(text)));
        }
    }

    private static void sendError(WsContext ctx, String err) {
        ctx.send(gson.toJson(new ErrorMessage(err)));
    }

    private static void broadcast(int gameID, ServerMessage msg) {
        Map<WsContext, WebSocketSessionWrapper> sessions = gameSessions.get(gameID);
        if (sessions == null) {
            return;
        }
        sessions.keySet().forEach(ctx -> ctx.send(gson.toJson(msg)));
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
