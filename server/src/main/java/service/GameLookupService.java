package service;

import dataaccess.DataAccess;
import dataaccess.DataAccessException;
import model.GameData;

public class GameLookupService {
    private final DataAccess dao;
    public GameLookupService(DataAccess dao) {
        this.dao = dao;
    }
    public GameData getGame(int gameID) {
        try {
            return dao.getGame(gameID).orElse(null);
        } catch (DataAccessException e) {
            return null;
        }
    }
}
