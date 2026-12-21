package org.benchmark.controller.login.appkotlin;

import io.smallrye.common.annotation.Blocking;
import jakarta.inject.Inject;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.Response;
import org.benchmark.auth.AuthService;
import org.benchmark.auth.UserAccount;
import org.benchmark.controller.login.AuthControllerSupport;
import org.benchmark.controller.login.AuthRequests.RegisterRequest;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;

@Path("/api/mobile/auth")
public class MobileRegisterController {
    @Inject
    AuthService auth;

    @Inject
    AuthControllerSupport support;

    @POST
    @Path("/register")
    @Blocking
    public Response register(
            RegisterRequest request,
            @HeaderParam("X-Frontend-Origin") String requestFrontendOrigin,
            @Context HttpHeaders headers) {
        if (request == null) {
            return support.error(400, "Datos de registro inválidos");
        }

        String frontendOrigin = requestFrontendOrigin == null
                ? support.verificationFrontendOrigin(headers)
                : support.trustedFrontendOrigin(requestFrontendOrigin);
        if (frontendOrigin == null) {
            return support.error(
                    400,
                    "El dominio de esta instancia no está autorizado para enviar enlaces de verificación. "
                            + "Configura AUTH_FRONTEND_ORIGIN con el origen público de este servidor.");
        }

        AuthService.RegistrationResult result = auth.register(
                request.username(),
                request.email(),
                request.password(),
                Boolean.TRUE.equals(request.terms()));
        if (!result.created() && !result.errors().isEmpty()) {
            boolean conflict = result.message().equals("El correo electrónico ya está registrado")
                    || result.message().equals("El nombre de usuario ya está en uso");
            String message = result.errors().values().stream().collect(Collectors.joining(". "));
            return Response.status(conflict ? 409 : 400)
                    .entity(Map.of(
                            "success", false,
                            "message", message.isBlank() ? result.message() : message,
                            "errors", result.errors()))
                    .build();
        }

        if (result.created() || result.verificationToken() != null) {
            boolean verificationPending = result.verificationToken() != null;
            AuthControllerSupport.VerificationEmailResult delivery = null;
            if (verificationPending) {
                UserAccount user = auth.userByEmail(request.email());
                delivery = support.sendVerification(
                        user.email,
                        user.username,
                        result.verificationToken(),
                        auth.isAdministrator(user.id),
                        frontendOrigin);
            }

            Map<String, Object> body = new LinkedHashMap<>();
            body.put("success", true);
            body.put(
                    "message",
                    delivery == null ? result.message() : result.message() + " " + delivery.message());
            body.put("accountStatus", verificationPending ? "verification_pending" : "created");
            body.put(
                    "notificationTitle",
                    delivery == null
                            ? "Cuenta lista para iniciar sesión"
                            : notificationTitle(delivery.status()));
            if (delivery != null) {
                body.put("emailSent", delivery.sent());
                body.put("emailStatus", delivery.status());
                if ("failed".equals(delivery.status())) {
                    body.put("emailError", delivery.message());
                }
                if (support.exposeDevelopmentTokens() && !delivery.sent()) {
                    body.put("devToken", result.verificationToken());
                }
            }
            return Response.status(result.created() ? 201 : 200).entity(body).build();
        }

        return Response.status(400)
                .entity(Map.of(
                        "success", false,
                        "message", result.message(),
                        "errors", result.errors()))
                .build();
    }

    private String notificationTitle(String emailStatus) {
        return switch (emailStatus) {
            case "sent" -> "Correo de verificación enviado";
            case "failed" -> "Tu cuenta sigue pendiente, no se envió el correo";
            default -> "Tu cuenta sigue pendiente, envío sin confirmar";
        };
    }
}
