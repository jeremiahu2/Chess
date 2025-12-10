package client;

import java.util.*;
import model.GameData;
import service.requests.*;
import websocket.messages.NotificationMessage;
import websocket.messages.LoadGameMessage;
import chess.*;

public class ChessClient implements NotificationHandler, WebSocketFacade.GameUpdateHandler {

    private final ServerFacade facade;
    private final String serverUrl;
    private final Scanner scanner = new Scanner(System.in);
    private final ChessBoardDrawer drawer = new ChessBoardDrawer();
    private final Map<Integer, GameData> lastListed = new HashMap<>();
    private WebSocketFacade wsFacade;
    private GameData currentGame;
    private String currentColor = "OBSERVER";

    public ChessClient(ServerFacade facade, String serverUrl) {
        this.facade = facade;
        this.serverUrl = serverUrl;
    }

    public void run() {
        displayMessageBelowBoard("Welcome to my CS240 Chess Game!");
        boolean loggedIn = false;
        while (true) {
            try {
                if (!loggedIn) loggedIn = preLoginLoop();
                else loggedIn = postLoginLoop();
            } catch (Exception e) {
                displayMessageBelowBoard("Error: " + e.getMessage());
            }
        }
    }

    private boolean preLoginLoop() {
        System.out.print("\nprelogin> ");
        String cmd = scanner.nextLine().trim().toLowerCase();
        switch (cmd) {
            case "register" -> doRegister();
            case "login" -> doLogin();
            case "quit" -> exit();
            default -> displayMessageBelowBoard("register | login | quit");
        }
        return isLoggedIn();
    }

    private boolean postLoginLoop() {
        System.out.print("\npostlogin> ");
        String cmd = scanner.nextLine().trim().toLowerCase();
        switch (cmd) {
            case "create" -> doCreate();
            case "list" -> doList();
            case "play" -> doPlay();
            case "observe" -> doObserve();
            case "logout" -> doLogout();
            case "quit" -> exit();
            default -> displayMessageBelowBoard("create | list | play | observe | logout | quit");
        }
        return isLoggedIn();
    }

    private void doRegister() {
        try {
            System.out.print("username: ");
            String u = scanner.nextLine();
            System.out.print("password: ");
            String p = scanner.nextLine();
            System.out.print("email: ");
            String e = scanner.nextLine();
            facade.register(new RegisterRequest(u, p, e));
            displayMessageBelowBoard("Registered and logged in");
        } catch (Exception e) {
            displayMessageBelowBoard("Registration failed");
        }
    }

    private void doLogin() {
        try {
            System.out.print("username: ");
            String u = scanner.nextLine();
            System.out.print("password: ");
            String p = scanner.nextLine();
            facade.login(new LoginRequest(u, p));
            displayMessageBelowBoard("Logged in");
        } catch (Exception e) {
            displayMessageBelowBoard("Login failed");
        }
    }

    private void doLogout() {
        try {
            facade.logout();
            lastListed.clear();
            displayMessageBelowBoard("Logged out");
        } catch (Exception e) {
            displayMessageBelowBoard("Logout failed");
        }
    }

    private void doCreate() {
        try {
            System.out.print("Game name: ");
            facade.createGame(new CreateGameRequest(scanner.nextLine()));
            displayMessageBelowBoard("Game created");
        } catch (Exception e) {
            displayMessageBelowBoard("Create failed");
        }
    }

    private void doList() {
        try {
            GameData[] games = facade.listGames();
            lastListed.clear();
            for (int i = 0; i < games.length; i++) {
                lastListed.put(i + 1, games[i]);
                displayMessageBelowBoard((i + 1) + ") " + games[i].gameName());
            }
        } catch (Exception e) {
            displayMessageBelowBoard("List failed");
        }
    }

    private void doPlay() {
        try {
            int idx = askGameNumber();
            GameData g = lastListed.get(idx);
            System.out.print("Color (white/black): ");
            String color = scanner.nextLine().toLowerCase();
            if (!color.equals("white") && !color.equals("black")) return;
            currentGame = g;
            currentColor = color.equals("white") ? "WHITE" : "BLACK";
            facade.joinGame(new JoinGameRequest(currentColor, g.gameID()));
            wsFacade = new WebSocketFacade(serverUrl, this, this);
            wsFacade.connect(facade.getAuthToken(), g.gameID());
            drawer.draw(currentGame, currentColor.equals("WHITE"));
            handleMoveLoop();
        } catch (Exception e) {
            displayMessageBelowBoard("Play failed");
        }
    }

    private void doObserve() {
        try {
            int idx = askGameNumber();
            GameData g = lastListed.get(idx);
            currentGame = g;
            currentColor = "OBSERVER";
            wsFacade = new WebSocketFacade(serverUrl, this, this);
            wsFacade.connect(facade.getAuthToken(), g.gameID());
            drawer.draw(currentGame, true);
            displayMessageBelowBoard("Observing game: " + g.gameName());
        } catch (Exception e) {
            displayMessageBelowBoard("Observe failed");
        }
    }

    private void handleMoveLoop() {
        boolean gameOver = false;
        while (true) {
            System.out.print(gameOver ? "leave: " : "move | resign | leave: ");
            String input = scanner.nextLine().trim().toLowerCase();
            if (input.equals("leave")) {
                try { wsFacade.leave(); } catch (Exception ignored) {}
                displayMessageBelowBoard("Left the game");
                return;
            }
            if (gameOver) {
                displayMessageBelowBoard("Game is over. You can only leave.");
                continue;
            }
            if (input.equals("resign")) {
                try { wsFacade.resign(); } catch (Exception ignored) {}
                handleGameEnd(currentColor.equals("WHITE") ? "BLACK" : "WHITE");
                gameOver = true;
                continue;
            }
            try {
                ChessPosition from = parsePosition(input, currentColor);
                if (from == null) throw new IllegalArgumentException();
                Collection<ChessMove> legal = currentGame.game().validMoves(from);
                if (legal == null || legal.isEmpty()) {
                    displayMessageBelowBoard("No valid moves from this square.");
                    continue;
                }
                drawer.setHighlightedSquares(movesToPositions(new HashSet<>(legal)));
                drawer.draw(currentGame, currentColor.equals("WHITE"));
                System.out.print("destination : ");
                input = scanner.nextLine().trim().toLowerCase();
                ChessPosition to = parsePosition(input, currentColor);
                if (to == null) throw new IllegalArgumentException();
                ChessMove move = new ChessMove(from, to, null);
                if (!legal.contains(move)) {
                    displayMessageBelowBoard("Move not legal");
                    drawer.setHighlightedSquares(Set.of());
                    continue;
                }
                wsFacade.makeMove(move);
                drawer.setHighlightedSquares(Set.of());
                if (currentGame.game().isInCheckmate(currentColor.equals("WHITE") ? ChessGame.TeamColor.BLACK : ChessGame.TeamColor.WHITE)) {
                    handleGameEnd(currentColor);
                    gameOver = true;
                } else if (currentGame.game().isInCheckmate(currentColor.equals("WHITE") ? ChessGame.TeamColor.WHITE : ChessGame.TeamColor.BLACK)) {
                    handleGameEnd(currentColor.equals("WHITE") ? "BLACK" : "WHITE");
                    gameOver = true;
                }
            } catch (Exception e) {
                displayMessageBelowBoard("Invalid input. Make sure coordinates are correct.");
                drawer.setHighlightedSquares(Set.of());
            }
        }
    }

    private ChessPosition parsePosition(String input, String color) {
        input = input.trim().toLowerCase();
        if (input.length() != 2) return null;
        char file = input.charAt(0);
        char rank = input.charAt(1);
        if (file < 'a' || file > 'h' || rank < '1' || rank > '8') return null;
        int col = file - 'a' + 1;
        int row = rank - '0';
        return new ChessPosition(row, col);
    }

    private Set<ChessPosition> movesToPositions(Set<ChessMove> moves) {
        Set<ChessPosition> pos = new HashSet<>();
        for (ChessMove m : moves) pos.add(m.getEndPosition());
        return pos;
    }

    @Override
    public void notify(NotificationMessage notification) {
        displayMessageBelowBoard(notification.getMessage());
        drawer.setHighlightedSquares(Set.of());
        if (currentGame != null) drawer.draw(currentGame, currentColor.equals("WHITE"));
    }

    @Override
    public synchronized void onLoadGame(LoadGameMessage msg) {
        if (msg == null || msg.getGame() == null) return;
        currentGame = msg.getGame();
        drawer.setHighlightedSquares(Set.of());
        drawer.draw(currentGame, currentColor.equals("WHITE"));
    }

    private int askGameNumber() {
        System.out.print("Game number: ");
        return Integer.parseInt(scanner.nextLine());
    }

    private boolean isLoggedIn() {
        try { facade.listGames(); return true; } catch (Exception e) { return false; }
    }

    private void exit() {
        displayMessageBelowBoard("Goodbye");
        System.exit(0);
    }

    private void displayMessageBelowBoard(String msg) {
        System.out.println("\n>>> " + msg + "\n");
    }

    private void handleGameEnd(String winnerColor) {
        if (currentColor.equals("OBSERVER")) displayMessageBelowBoard("Game ended. Winner: " + winnerColor);
        else if (currentColor.equals(winnerColor)) displayMessageBelowBoard("Congratulations! You won!");
        else displayMessageBelowBoard("You lost. Better luck next time!");
    }
}
