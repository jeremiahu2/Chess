package client;

import java.util.*;
import model.GameData;
import service.requests.*;
import websocket.messages.NotificationMessage;
import websocket.messages.LoadGameMessage;
import chess.ChessMove;
import chess.ChessPosition;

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

    private JoinGameRequest makeJoinRequest(String gameIdString, String color) {
        int gameID;
        try {
            gameID = Integer.parseInt(gameIdString);
        } catch (NumberFormatException e) {
            throw new RuntimeException("Invalid game id: " + gameIdString);
        }
        String playerColor = null;
        if (color != null) {
            if (color.equalsIgnoreCase("white")) {
                playerColor = "WHITE";
            } else if (color.equalsIgnoreCase("black")) {
                playerColor = "BLACK";
            } else {
                throw new RuntimeException("Invalid color: " + color);
            }
        }
        return new JoinGameRequest(playerColor, gameID);
    }

    private int askGameNumber() {
        if (lastListed.isEmpty()) {
            throw new RuntimeException("No games listed. Run 'list' first.");
        }
        System.out.print("Enter game number :");
        String s = scanner.nextLine().trim();
        try {
            int n = Integer.parseInt(s);
            if (!lastListed.containsKey(n)) {
                throw new RuntimeException("Invalid Number.");
            }
            return n;
        } catch (NumberFormatException e) {
            throw new RuntimeException("Please enter a valid number.");
        }
    }

    private boolean isLoggedIn() {
        try {
            facade.listGames();
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private void exit() {
        System.out.println("Goodbye!");
        System.exit(0);
    }

    private String safe(String s, String fallback) {
        return (s == null || s.isBlank()) ? fallback : s;
    }
}
