package org.benchmark.controller.admin;

import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.Response;
import org.benchmark.auth.AuthService;
import org.benchmark.auth.UserAccount;
import org.benchmark.controller.login.AuthControllerSupport;
import org.benchmark.identity.FederationAllianceService;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;

class FederationAlliancesAdminResourceTest {
    @Test
    void deniesAllianceListToNonAdministrators() {
        FederationAlliancesAdminResource resource = resource(false);

        Response response = resource.list(null);

        assertEquals(403, response.getStatus());
    }

    @Test
    void listsAlliancesForAdministrators() {
        FederationAlliancesAdminResource resource = resource(true);

        Response response = resource.list(null);

        assertEquals(200, response.getStatus());
        assertEquals("no-store", response.getHeaderString("Cache-Control"));
    }

    private FederationAlliancesAdminResource resource(boolean administrator) {
        FederationAlliancesAdminResource resource = new FederationAlliancesAdminResource();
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
        resource.alliances = new FederationAllianceService() {
            @Override
            public List<AllianceView> listAlliances() {
                return List.of();
            }
        };
        return resource;
    }
}
