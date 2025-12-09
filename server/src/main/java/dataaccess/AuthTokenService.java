package dataaccess;

import java.util.Optional;
import model.AuthData;

public class AuthTokenService {
    private final AuthTokenDAO authTokenDAO;

    public AuthTokenService(AuthTokenDAO authTokenDAO) {
        this.authTokenDAO = authTokenDAO;
    }

    public String validateToken(String token) throws DataAccessException {
        if (token == null || token.isEmpty()) {
            return null;
        }
        Optional<AuthData> authOpt = authTokenDAO.getAuth(token);
        return authOpt.map(AuthData::username).orElse(null);
    }
}
