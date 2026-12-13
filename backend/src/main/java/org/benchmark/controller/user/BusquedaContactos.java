package org.benchmark.controller.user;

import io.smallrye.common.annotation.Blocking;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.benchmark.auth.AuthService;
import org.benchmark.auth.UserAccount;
import org.benchmark.controller.login.AuthControllerSupport;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

@Path("/api/mobile/contacts")
@Produces(MediaType.APPLICATION_JSON)
public class BusquedaContactos {
    @Inject
    AuthService auth;

    @Inject
    AuthControllerSupport authSupport;

    @Inject
    EntityManager entityManager;

    @GET
    @Path("/search")
    @Blocking
    public Response search(@QueryParam("email") String email, @Context HttpHeaders headers) {
        String token = authSupport.bearerToken(headers);
        if (token == null || !auth.isMobileSession(token)) {
            return authSupport.error(401, "Se requiere una sesión activa de la app móvil.");
        }

        Optional<UserAccount> currentUser = auth.currentUser(token);
        if (currentUser.isEmpty()) {
            return authSupport.error(401, "Autenticación requerida.");
        }

        String normalizedEmail = email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
        if (normalizedEmail.length() > 255
                || !normalizedEmail.matches("^[a-z0-9+_.-]+@[a-z0-9.-]+\\.[a-z]{2,}$")) {
            return authSupport.error(400, "Escribe un correo electrónico válido.");
        }

        List<UserAccount> matches = entityManager.createQuery(
                        "FROM UserAccount u WHERE LOWER(u.email) = :email "
                                + "AND u.emailVerified = true AND u.enabled = true AND u.blocked = false "
                                + "AND u.id <> :currentUserId",
                        UserAccount.class)
                .setParameter("email", normalizedEmail)
                .setParameter("currentUserId", currentUser.get().id)
                .getResultList();

        List<Map<String, Object>> contacts = matches.stream()
                .map(this::contactDto)
                .toList();
        return Response.ok(Map.of("success", true, "contacts", contacts))
                .header("Cache-Control", "no-store")
                .build();
    }

    private Map<String, Object> contactDto(UserAccount user) {
        Map<String, Object> contact = new LinkedHashMap<>();
        contact.put("id", user.id);
        contact.put("username", user.username);
        contact.put("email", user.email);
        contact.put("firstName", user.firstName);
        contact.put("lastName", user.lastName);
        contact.put("picture", user.picture);
        return contact;
    }
}