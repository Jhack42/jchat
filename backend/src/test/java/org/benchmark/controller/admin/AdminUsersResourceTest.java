package org.benchmark.controller.admin;

import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.Response;
import org.benchmark.auth.AuthService;
import org.benchmark.auth.UserAccount;
import org.benchmark.controller.login.AuthControllerSupport;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;

class AdminUsersResourceTest {
    @Test
    void deniesUserListToNonAdministrators() {
        AdminUsersResource resource = resourceForNonAdministrator();

        Response response = resource.list(null);

        assertEquals(403, response.getStatus());
    }

    @Test
    void deniesUserDeletionToNonAdministrators() {
        AdminUsersResource resource = resourceForNonAdministrator();

        Response response = resource.delete(2L, null);

        assertEquals(403, response.getStatus());
    }

    @Test
    void deniesIdentityDeletionToNonAdministrators() {
        AdminUsersResource resource = resourceForNonAdministrator();

        Response response = resource.deleteIdentity(2L, null);

        assertEquals(403, response.getStatus());
    }

    @Test
    void allowsAdministratorToDeleteIdentity() {
        AdminUsersResource resource = resourceForAdministrator();

        Response response = resource.deleteIdentity(2L, null);

        assertEquals(200, response.getStatus());
    }

    @Test
    void deniesRoleAssignmentToNonAdministrators() {
        AdminUsersResource resource = resourceForNonAdministrator();

        Response response = resource.updateRole(
                2L,
                new AdminUsersResource.RoleUpdateRequest("ROLE_ADMIN"),
                null);

        assertEquals(403, response.getStatus());
    }

    @Test
    void allowsAdministratorToChangeRoleToRegularUser() {
        AdminUsersResource resource = resourceForAdministrator();

        Response response = resource.updateRole(
                2L,
                new AdminUsersResource.RoleUpdateRequest("ROLE_USER"),
                null);

        assertEquals(200, response.getStatus());
    }

    @Test
    void rejectsUnknownRole() {
        AdminUsersResource resource = resourceForAdministrator();

        Response response = resource.updateRole(
                2L,
                new AdminUsersResource.RoleUpdateRequest("ROLE_SUPERADMIN"),
                null);

        assertEquals(400, response.getStatus());
    }

    private AdminUsersResource resourceForNonAdministrator() {
        AdminUsersResource resource = new AdminUsersResource();
        resource.auth = new AuthService() {
            @Override
            public Optional<UserAccount> currentUser(String token) {
                UserAccount user = new UserAccount();
                user.id = 1L;
                return Optional.of(user);
            }

            @Override
            public boolean isAdministrator(long userId) {
                return false;
            }
        };
        resource.authSupport = new AuthControllerSupport() {
            @Override
            public String tokenFrom(HttpHeaders headers) {
                return "test-session";
            }
        };
        return resource;
    }

    private AdminUsersResource resourceForAdministrator() {
        AdminUsersResource resource = new AdminUsersResource();
        resource.auth = new AuthService() {
            @Override
            public Optional<UserAccount> currentUser(String token) {
                UserAccount user = new UserAccount();
                user.id = 1L;
                return Optional.of(user);
            }

            @Override
            public boolean isAdministrator(long userId) {
                return true;
            }

            @Override
            public boolean changeRegisteredUserRole(
                    long currentAdministratorId,
                    long targetUserId,
                    String targetRole) {
                return true;
            }

            @Override
            public boolean deleteUserIdentity(long targetUserId) {
                return true;
            }

            @Override
            public List<AdministratorUser> administratorUsers(long currentAdministratorId) {
                return List.of(new AdministratorUser(
                        2L,
                        "Usuario",
                        "usuario@example.com",
                        true,
                        false,
                        true,
                        true,
                        null,
                        null,
                        null,
                        0,
                        0,
                        false));
            }
        };
        resource.authSupport = new AuthControllerSupport() {
            @Override
            public String tokenFrom(HttpHeaders headers) {
                return "test-session";
            }
        };
        return resource;
    }
}
