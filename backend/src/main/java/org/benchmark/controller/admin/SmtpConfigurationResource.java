package org.benchmark.controller.admin;

import jakarta.inject.Inject;
import io.smallrye.common.annotation.Blocking;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.benchmark.auth.AuthService;
import org.benchmark.auth.EmailService;
import org.benchmark.auth.SmtpConfigurationService;
import org.benchmark.auth.UserAccount;
import org.benchmark.controller.login.AuthControllerSupport;

import java.util.Map;
import java.util.Optional;

@Path("/api/admin/smtp")
@Consumes(MediaType.APPLICATION_JSON)
@Produces(MediaType.APPLICATION_JSON)
public class SmtpConfigurationResource {
    @Inject
    AuthService auth;

    @Inject
    AuthControllerSupport authSupport;

    @Inject
    SmtpConfigurationService smtpConfiguration;

    @Inject
    EmailService emailService;

    public record UpdateRequest(
            String from,
            String host,
            int port,
            String username,
            String password,
            String startTls,
            int timeoutSeconds,
            boolean mock,
            String login,
            boolean tls,
            String authMethods,
            boolean verificationEnabled) {
        SmtpConfigurationService.Update toUpdate() {
            return new SmtpConfigurationService.Update(from, host, port, username, password,
                    startTls, timeoutSeconds, mock, login, tls, authMethods, verificationEnabled);
        }
    }

    private record Authorization(UserAccount administrator, Response error) {
    }

    @GET
    @Blocking
    public Response get(@Context HttpHeaders headers) {
        Authorization authorization = authorize(headers);
        if (authorization.error() != null) return authorization.error();
        return Response.ok(Map.of("settings", smtpConfiguration.getSettings()))
                .header("Cache-Control", "no-store")
                .build();
    }

    @PUT
    @Blocking
    public Response update(UpdateRequest request, @Context HttpHeaders headers) {
        Authorization authorization = authorize(headers);
        if (authorization.error() != null) return authorization.error();
        if (request == null) return authSupport.error(400, "Datos de configuración requeridos.");
        try {
            SmtpConfigurationService.SettingsView settings =
                    smtpConfiguration.update(request.toUpdate(), authorization.administrator().id);
            return Response.ok(Map.of(
                    "success", true,
                    "message", "Configuración SMTP guardada.",
                    "settings", settings))
                    .header("Cache-Control", "no-store")
                    .build();
        } catch (IllegalArgumentException e) {
            return authSupport.error(400, e.getMessage());
        } catch (IllegalStateException e) {
            return authSupport.error(500,
                    "No se pudo proteger la contraseña SMTP. Verifica SMTP_CONFIG_ENCRYPTION_KEY.");
        }
    }

    @POST
    @Path("/test")
    @Blocking
    public Response sendTest(@Context HttpHeaders headers) {
        Authorization authorization = authorize(headers);
        if (authorization.error() != null) return authorization.error();
        try {
            if (!emailService.sendTest(authorization.administrator().email)) {
                return Response.status(409).entity(Map.of(
                        "success", false,
                        "message", "El modo de prueba está activo; no se envió ningún correo."))
                        .header("Cache-Control", "no-store")
                        .build();
            }
            smtpConfiguration.markTested(authorization.administrator().id);
            return Response.ok(Map.of(
                    "success", true,
                    "message", "Correo de prueba enviado a " + authorization.administrator().email + "."))
                    .header("Cache-Control", "no-store")
                    .build();
        } catch (EmailService.MailConfigurationException e) {
            return authSupport.error(400, e.getMessage());
        } catch (EmailService.MailDeliveryException e) {
            return Response.status(502).entity(Map.of(
                    "success", false,
                    "message", e.getMessage(),
                    "diagnostic", e.diagnostic()))
                    .header("Cache-Control", "no-store")
                    .build();
        }
    }

    private Authorization authorize(HttpHeaders headers) {
        Optional<UserAccount> current = auth.currentUser(authSupport.tokenFrom(headers));
        if (current.isEmpty()) {
            return new Authorization(null,
                    authSupport.error(401, "Debes iniciar sesión para administrar SMTP."));
        }
        if (!auth.isAdministrator(current.get().id)) {
            return new Authorization(null,
                    authSupport.error(403, "Solo un administrador puede configurar el correo."));
        }
        return new Authorization(current.get(), null);
    }
}
