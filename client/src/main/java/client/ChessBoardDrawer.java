package client;

import chess.*;
import model.GameData;
import ui.EscapeSequences;
import java.util.HashSet;
import java.util.Set;

public class ChessBoardDrawer {
    private Set<ChessPosition> highlightedSquares = new HashSet<>();
    public void setHighlightedSquares(Set<ChessPosition> squares) {
        this.highlightedSquares = squares != null ? squares : new HashSet<>();
    }

    public void draw(GameData data, boolean whitePerspective) {
        ChessBoard board = extractBoard(data);
        if (board == null) {
            board = new ChessBoard();
            board.resetBoard();
        }
        render(board, whitePerspective, data);
    }

    private ChessBoard extractBoard(GameData data) {
        if (data == null) return null;
        try {
            var game = data.game();
            if (game == null) return null;
            try {
                var m = game.getClass().getMethod("getBoard");
                Object res = m.invoke(game);
                if (res instanceof ChessBoard) return (ChessBoard) res;
            } catch (NoSuchMethodException ignored) {}
            try {
                var m = game.getClass().getMethod("board");
                Object res = m.invoke(game);
                if (res instanceof ChessBoard) return (ChessBoard) res;
            } catch (NoSuchMethodException ignored) {}
        } catch (Exception ignored) {}
        return null;
    }

    private void render(ChessBoard board, boolean whitePerspective, GameData data) {
        final String reset = EscapeSequences.RESET_BG_COLOR + EscapeSequences.RESET_TEXT_COLOR;
        final String lightBg = EscapeSequences.SET_BG_COLOR_WHITE;
        final String darkBg = EscapeSequences.SET_BG_COLOR_LIGHT_GREY;
        final String highlightBg = EscapeSequences.SET_BG_COLOR_YELLOW;
        ChessGame.TeamColor turn = data != null && data.game() != null ? data.game().getTeamTurn() : null;
        System.out.println("Turn: " + (turn == ChessGame.TeamColor.WHITE ? "White" : "Black"));
        System.out.print("    ");
        if (whitePerspective) {
            for (char f = 'a'; f <= 'h'; f++) System.out.print("  " + f + " ");
        } else {
            for (char f = 'h'; f >= 'a'; f--) System.out.print("  " + f + " ");
        }
        System.out.println();

        if (whitePerspective) {
            for (int rank = 8; rank >= 1; rank--) {
                System.out.printf(" %d  ", rank);
                for (int file = 1; file <= 8; file++) {
                    boolean lightSquare = squareIsLight(rank, file);
                    ChessPosition pos = new ChessPosition(rank, file);
                    String bg = highlightedSquares.contains(pos) ? highlightBg : (lightSquare ? lightBg : darkBg);
                    String cell = cellString(board, rank, file);
                    System.out.print(bg + cell + reset);
                }
                System.out.printf("  %d%n", rank);
            }
        } else {
            for (int rank = 1; rank <= 8; rank++) {
                System.out.printf(" %d  ", rank);
                for (int file = 8; file >= 1; file--) {
                    boolean lightSquare = squareIsLight(rank, file);
                    ChessPosition pos = new ChessPosition(rank, file);
                    String bg = highlightedSquares.contains(pos) ? highlightBg : (lightSquare ? lightBg : darkBg);
                    String cell = cellString(board, rank, file);
                    System.out.print(bg + cell + reset);
                }
                System.out.printf("  %d%n", rank);
            }
        }
        System.out.print("     ");
        if (whitePerspective) {
            for (char f = 'a'; f <= 'h'; f++) System.out.print("  " + f + " ");
        } else {
            for (char f = 'h'; f >= 'a'; f--) System.out.print("  " + f + " ");
        }
        System.out.println();
    }

    private boolean squareIsLight(int rank, int file) {
        int rIndex = 8 - rank;
        int cIndex = file - 1;
        return ((rIndex + cIndex) % 2 == 0);
    }

    private String cellString(ChessBoard board, int rank, int file) {
        try {
            ChessPosition pos = new ChessPosition(rank, file);
            ChessPiece p = board.getPiece(pos);
            if (p == null) return EscapeSequences.EMPTY;
            ChessPiece.PieceType type = p.getPieceType();
            boolean white = p.getTeamColor() == ChessGame.TeamColor.WHITE;
            String blackPieceColor = EscapeSequences.SET_TEXT_COLOR_DARK_GREY;
            return switch (type) {
                case KING -> white ? EscapeSequences.WHITE_KING : blackPieceColor + EscapeSequences.BLACK_KING;
                case QUEEN -> white ? EscapeSequences.WHITE_QUEEN : blackPieceColor + EscapeSequences.BLACK_QUEEN;
                case ROOK -> white ? EscapeSequences.WHITE_ROOK : blackPieceColor + EscapeSequences.BLACK_ROOK;
                case BISHOP -> white ? EscapeSequences.WHITE_BISHOP : blackPieceColor + EscapeSequences.BLACK_BISHOP;
                case KNIGHT -> white ? EscapeSequences.WHITE_KNIGHT : blackPieceColor + EscapeSequences.BLACK_KNIGHT;
                case PAWN -> white ? EscapeSequences.WHITE_PAWN : blackPieceColor + EscapeSequences.BLACK_PAWN;
                default -> " ? ";
            };
        } catch (Exception e) {
            return " ? ";
        }
    }
}
