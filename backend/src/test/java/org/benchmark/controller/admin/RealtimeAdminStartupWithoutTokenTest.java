package org.benchmark.controller.admin;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import jakarta.inject.Inject;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.Response;
import org.benchmark.auth.AuthService;
import org.benchmark.auth.UserAccount;
import org.benchmark.controller.login.AuthControllerSupport;
import org.eclipse.microprofile.config.Config;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Optional;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;
import static org.junit.jupiter.api.Assertions.assertEquals;

@QuarkusTest
@TestProfile(RealtimeAdminStartupWithoutTokenTest.EmptyAdminTokenProfile.class)
class RealtimeAdminStartupWithoutTokenTest {
    @Inject
    Config config;

    @Test
    void applicationStartsWithEmptyAdminTokenAndKeepsRealtimeEndpointProtected() {
        given()
                .when()
                .get("/api/admin/realtime/status")
                .then()
                .statusCode(401)
                .body("success", equalTo(false));
    }

    @Test
    void emptyConfiguredTokenIsRejectedWithoutRustRequest() {
        RealtimeAdminResource resource = new RealtimeAdminResource();
        resource.config = config;
        resource.realtimeAdminToken = Optional.empty();
        resource.auth = new AuthService() {
            @Override
            public Optional<UserAccount> currentUser(String sessionToken) {
                UserAccount user = new UserAccount();
                user.id = 1L;
                return Optional.of(user);
            }

            @Override
            public boolean isAdministrator(long userId) {
                return true;
            }
        };
        resource.authSupport = new AuthControllerSupport() {
            @Override
            public String tokenFrom(HttpHeaders headers) {
                return "test-session";
            }
        };

        Response response = resource.status(null);

        assertEquals(503, response.getStatus());
        assertEquals(
                "REALTIME_ADMIN_TOKEN está configurado vacío.",
                ((Map<?, ?>) response.getEntity()).get("message"));
    }

    public static class EmptyAdminTokenProfile implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            return Map.of(
                    "realtime.admin.token", "",
                    "quarkus.log.file.enabled", "false",
                    "quarkus.http.test-port", "9016");
        }
    }
}
