package org.benchmark.controller.login.nextjs;

import jakarta.inject.Inject;
import io.smallrye.common.annotation.Blocking;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.Response;
import org.benchmark.auth.AuthService;
import org.benchmark.auth.GoogleOAuthConfigurationService;
import org.benchmark.auth.QrLoginService;
import org.benchmark.auth.UserAccount;
import org.benchmark.controller.login.AuthControllerSupport;
import org.benchmark.controller.login.AuthRequests.RegisterRequest;
import org.benchmark.controller.login.AuthRequests.EmailVerificationRequest;

import java.util.LinkedHashMap;
import java.util.Map;

@Path("/api/auth")
public class RegisterController {
    @Inject
    AuthService auth;

    @Inject
    AuthControllerSupport support;

    @Inject
    QrLoginService qrLoginService;

    @Inject
    GoogleOAuthConfigurationService googleOAuthConfiguration;

    @GET
    @Path("/setup/status")
    @Blocking
    public Response setupStatus() {
        boolean registrationOpen = auth.isInitialRegistrationOpen();
        return Response.ok(Map.of(
                "registrationOpen", registrationOpen,
                "qrLoginEnabled", !registrationOpen && qrLoginService.isEnabled(),
                "googleLoginEnabled", googleOAuthConfiguration.getSettings().enabled()))
                .header("Cache-Control", "no-store")
                .build();
    }

    @POST
    @Path("/register")
    @Blocking
    public Response register(RegisterRequest request,
            @HeaderParam("X-Frontend-Origin") String requestFrontendOrigin,
            @Context HttpHeaders headers) {
        if (request == null) {
            return support.error(400, "Datos de registro inválidos");
        }
        AuthService.RegistrationResult result = auth.register(
                request.username(), request.email(), request.password(), Boolean.TRUE.equals(request.terms()));
        if (!result.created() && !result.errors().isEmpty()) {
            boolean conflict = result.message().equals("El correo electrónico ya está registrado")
                    || result.message().equals("El nombre de usuario ya está en uso");
            return Response.status(conflict ? 409 : 400)
                    .entity(Map.of("success", false, "message", result.message(), "errors", result.errors()))
                    .build();
        }
        if (result.created() || result.verificationToken() != null) {
            boolean verificationPending = result.verificationToken() != null;
            AuthControllerSupport.VerificationEmailResult delivery = null;
            if (verificationPending) {
                UserAccount user = auth.userByEmail(request.email());
                delivery = support.sendVerification(user.email, user.username, result.verificationToken(),
                        auth.isAdministrator(user.id), requestFrontendOrigin == null
                                ? support.verificationFrontendOrigin(headers)
                                : support.frontendOrigin(requestFrontendOrigin));
            }
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("success", true);
            body.put("message", delivery == null
                    ? result.message()
                    : result.message() + " " + delivery.message());
            body.put("accountStatus", verificationPending ? "verification_pending" : "created");
            body.put("notificationTitle", delivery == null
                    ? "Cuenta lista para iniciar sesión"
                    : notificationTitle(verificationPending, delivery.status()));
            if (delivery != null) {
                body.put("emailSent", delivery.sent());
                body.put("emailStatus", delivery.status());
            }
            if (delivery != null && "failed".equals(delivery.status())) {
                body.put("emailError", delivery.message());
            }
            if (delivery != null && support.exposeDevelopmentTokens() && !delivery.sent()) {
                body.put("devToken", result.verificationToken());
            }
            return Response.status(result.created() ? 201 : 200).entity(body).build();
        }
        return Response.status(400).entity(Map.of(
                "success", false,
                "message", result.message(),
                "errors", result.errors()
        )).build();
    }

    private String notificationTitle(boolean verificationPending, String emailStatus) {
        return switch (emailStatus) {
            case "sent" -> "Correo de verificación enviado";
            case "failed" -> verificationPending
                    ? "Tu cuenta sigue pendiente, no se envió el correo"
                    : "Cuenta creada, no se envió el correo";
            default -> verificationPending
                    ? "Tu cuenta sigue pendiente, envío sin confirmar"
                    : "Cuenta creada, envío sin confirmar";
        };
    }

    @GET
    @Path("/verify-email")
    public Response verifyEmail(@QueryParam("token") String token) {
        if (!auth.verifyEmail(token)) {
            return support.error(400, "Token de verificación inválido o expirado");
        }
        return Response.ok(Map.of("success", true,
                "message", "Email verificado exitosamente. Ya puedes iniciar sesión.")).build();
    }

    @POST
    @Path("/verify-email")
    @Blocking
    public Response verifyEmail(EmailVerificationRequest request) {
        String token = request == null ? null : request.token();
        if (token == null || token.isBlank()) {
            return support.error(400, "Falta el token de verificación.");
        }
        if (!auth.verifyEmail(token)) {
            return support.error(400, "Token de verificación inválido o expirado");
        }
        return Response.ok(Map.of(
                "success", true,
                "message", "Email verificado exitosamente. Ya puedes iniciar sesión."))
                .build();
    }
}
