package org.benchmark.controller.admin;

import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.Response;
import org.benchmark.auth.AuthService;
import org.benchmark.auth.UserAccount;
import org.benchmark.controller.login.AuthControllerSupport;
import org.benchmark.identity.FederationDirectoryService;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;

class FederationServersResourceTest {
    @Test
    void deniesFederationDirectoryToNonAdministrators() {
        FederationServersResource resource = resource(false);

        Response response = resource.list(null);

        assertEquals(403, response.getStatus());
    }

    @Test
    void returnsKnownFederationServersForAdministrators() {
        FederationServersResource resource = resource(true);

        Response response = resource.list(null);

        assertEquals(200, response.getStatus());
        assertEquals("no-store", response.getHeaderString("Cache-Control"));
    }

    private FederationServersResource resource(boolean administrator) {
        FederationServersResource resource = new FederationServersResource();
        resource.auth = new AuthService() {
            @Override
            public Optional<UserAccount> currentUser(String token) {
                UserAccount user = new UserAccount();
                user.id = 1L;
                return Optional.of(user);
            }

            @Override
            public boolean isAdministrator(long userId) {
                return administrator;
            }
        };
        resource.authSupport = new AuthControllerSupport() {
            @Override
            public String tokenFrom(HttpHeaders headers) {
                return "test-session";
            }
        };
        resource.federationDirectory = new FederationDirectoryService() {
            @Override
            public List<KnownServer> listKnownServers() {
                return List.of();
            }
        };
        return resource;
    }
}
