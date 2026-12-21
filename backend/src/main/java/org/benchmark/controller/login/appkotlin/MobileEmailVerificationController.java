package org.benchmark.controller.login.appkotlin;

import jakarta.inject.Inject;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.core.Response;
import org.benchmark.auth.AuthService;
import org.benchmark.controller.login.AuthControllerSupport;
import org.benchmark.controller.login.AuthRequests.EmailVerificationRequest;

import java.util.Map;

@Path("/api/mobile/auth")
public class MobileEmailVerificationController {
    @Inject
    AuthService auth;

    @Inject
    AuthControllerSupport support;

    @POST
    @Path("/verify-email")
    public Response verifyEmail(EmailVerificationRequest request) {
        String token = request == null ? null : request.token();
        if (token == null || token.isBlank()) {
            return support.error(400, "Falta el token de verificación.");
        }
        if (!auth.verifyEmail(token)) {
            return support.error(400, "Token de verificación inválido o expirado.");
        }
        return Response.ok(Map.of(
                "success", true,
                "message", "Correo verificado correctamente. Ya puedes iniciar sesión en esta instancia."))
                .build();
    }
}
