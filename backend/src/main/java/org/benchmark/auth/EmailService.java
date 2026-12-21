package org.benchmark.auth;

import io.vertx.core.Vertx;
import io.vertx.ext.mail.LoginOption;
import io.vertx.ext.mail.MailClient;
import io.vertx.ext.mail.MailConfig;
import io.vertx.ext.mail.MailMessage;
import io.vertx.ext.mail.StartTLSOptions;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

@ApplicationScoped
public class EmailService {
    private static final Logger LOG = Logger.getLogger(EmailService.class);

    public static final class MailConfigurationException extends IllegalStateException {
        public MailConfigurationException(String message) {
            super(message);
        }

        public MailConfigurationException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    public static final class MailDeliveryException extends IllegalStateException {
        private final String diagnostic;

        public MailDeliveryException(String message, String diagnostic, Throwable cause) {
            super(message, cause);
            this.diagnostic = diagnostic;
        }

        public String diagnostic() {
            return diagnostic;
        }
    }

    @Inject
    Vertx vertx;

    @Inject
    SmtpConfigurationService smtpConfiguration;

    @ConfigProperty(name = "auth.frontend-origin")
    String frontendOrigin;

    public void sendVerification(
            String email, String username, String token, boolean administrator, String requestFrontendOrigin) {
        String link = normalizeFrontendOrigin(requestFrontendOrigin) + "/verify-email?token="
                + URLEncoder.encode(token, StandardCharsets.UTF_8);
        String name = escapeHtml(username);
        String greeting = administrator ? "Hola, Admin " : "Hola, ";
        String administratorNote = administrator
                ? "<div style=\"margin:24px 0;padding:16px 18px;border:1px solid #c7d2fe;"
                        + "border-radius:12px;background:#eef2ff;color:#312e81;font-size:14px;line-height:22px\">"
                        + "<strong>Administrador de JChat</strong><br>"
                        + "Fuiste la primera persona en registrarte y se te asignó el rol de administrador.</div>"
                : "";
        String body = "<p style=\"margin:0 0 18px;font-size:18px;font-weight:700;color:#111827\">"
                + greeting + name + "</p>"
                + "<p style=\"margin:0 0 16px;font-size:15px;line-height:25px;color:#475569\">"
                + "Gracias por unirte a JChat. Confirma tu dirección de correo para activar tu cuenta "
                + "y empezar a conversar de forma segura.</p>"
                + administratorNote
                + button(link, "Verificar mi correo electrónico")
                + "<p style=\"margin:0;font-size:13px;line-height:21px;color:#64748b\">"
                + "Si abres este enlace en un dispositivo con JChat instalado y el dominio asociado, "
                + "se abrirá la aplicación. En caso contrario, podrás confirmar tu correo desde el navegador.</p>"
                + "<p style=\"margin:20px 0 0;font-size:13px;line-height:21px;color:#64748b\">"
                + "Este enlace es válido durante 24 horas. Si no solicitaste esta cuenta, puedes ignorar este mensaje.</p>";
        send(email, "Verifica tu correo · JChat", htmlEmail("Verificación de cuenta", body));
    }

    public void sendPasswordReset(String email, String username, String token, String requestFrontendOrigin) {
        String link = normalizeFrontendOrigin(requestFrontendOrigin) + "/email-redirect?type=reset-password&token="
                + URLEncoder.encode(token, StandardCharsets.UTF_8);
        String name = escapeHtml(username);
        String body = "<p style=\"margin:0 0 18px;font-size:18px;font-weight:700;color:#111827\">"
                + "Hola, " + name + "</p>"
                + "<p style=\"margin:0 0 16px;font-size:15px;line-height:25px;color:#475569\">"
                + "Recibimos una solicitud para restablecer la contraseña de tu cuenta de JChat.</p>"
                + button(link, "Restablecer contraseña")
                + "<p style=\"margin:20px 0 0;font-size:13px;line-height:21px;color:#64748b\">"
                + "Este enlace es válido durante 1 hora. Si no solicitaste el cambio, puedes ignorar este mensaje.</p>";
        send(email, "Restablece tu contraseña · JChat", htmlEmail("Recuperación de contraseña", body));
    }

    public boolean sendTest(String email) {
        String body = "<p>La configuración SMTP de JChat está funcionando correctamente.</p>";
        return send(email, "Prueba SMTP de JChat", htmlEmail("Correo de prueba", body));
    }

    private boolean send(String email, String subject, String html) {
        SmtpConfigurationService.RuntimeSettings settings = smtpConfiguration.getRuntimeSettings();
        if (settings.mock()) {
            LOG.info("Skipping SMTP delivery because mock mode is enabled");
            return false;
        }
        long deliveryTimeoutSeconds = deliveryTimeoutSeconds(settings.timeoutSeconds());
        MailConfig mailConfig = new MailConfig()
                .setHostname(settings.host())
                .setPort(settings.port())
                .setStarttls(StartTLSOptions.valueOf(settings.startTls()))
                .setSsl(settings.tls())
                .setLogin(LoginOption.valueOf(settings.login()))
                .setAuthMethods(settings.authMethods())
                .setConnectTimeout(Math.multiplyExact(settings.timeoutSeconds(), 1000))
                .setIdleTimeout(Math.multiplyExact(settings.timeoutSeconds(), 1000));
        if (!settings.username().isBlank()) {
            mailConfig.setUsername(settings.username());
        }
        if (!settings.password().isBlank()) {
            mailConfig.setPassword(settings.password());
        }

        MailClient client = MailClient.create(vertx, mailConfig);
        LOG.infof("Sending email via configured SMTP host=%s port=%d", settings.host(), settings.port());
        try {
            client.sendMail(new MailMessage()
                            .setFrom(settings.from())
                            .setTo(email)
                            .setSubject(subject)
                            .setHtml(html))
                    .toCompletionStage()
                    .toCompletableFuture()
                    .get(deliveryTimeoutSeconds, TimeUnit.SECONDS);
            LOG.info("SMTP email sent successfully");
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            String diagnostic = diagnosticSummary(e, settings, email);
            LOG.error("SMTP email send was interrupted: " + diagnostic, e);
            throw new MailDeliveryException(
                    "El envío del correo fue interrumpido.", diagnostic, e);
        } catch (TimeoutException e) {
            String diagnostic = timeoutDiagnosticSummary(
                    e, settings, email, deliveryTimeoutSeconds);
            LOG.error("SMTP email send timed out: " + diagnostic, e);
            throw new MailDeliveryException(
                    "El envío SMTP excedió el tiempo máximo de espera.",
                    diagnostic,
                    e);
        } catch (ExecutionException e) {
            if (isTimeoutFailure(e)) {
                String diagnostic = timeoutDiagnosticSummary(
                        e, settings, email, deliveryTimeoutSeconds);
                LOG.error("SMTP email send timed out: " + diagnostic, e);
                throw new MailDeliveryException(
                        "El envío SMTP excedió el tiempo máximo de espera.",
                        diagnostic,
                        e);
            }
            String diagnostic = diagnosticSummary(e, settings, email);
            LOG.error("SMTP email send failed: " + diagnostic, e);
            throw new MailDeliveryException(
                    "No se pudo enviar el correo. Revisa la configuración SMTP y vuelve a probar.",
                    diagnostic,
                    e);
        } catch (RuntimeException e) {
            String diagnostic = diagnosticSummary(e, settings, email);
            LOG.error("SMTP email send failed: " + diagnostic, e);
            throw new MailDeliveryException(
                    "No se pudo enviar el correo. Revisa la configuración SMTP y vuelve a probar.",
                    diagnostic,
                    e);
        } finally {
            client.close().onFailure(error -> LOG.warn("Unable to close SMTP client", error));
        }
    }

    static long deliveryTimeoutSeconds(int configuredTimeoutSeconds) {
        return Math.min(120L, Math.max(30L, configuredTimeoutSeconds * 4L));
    }

    static boolean isTimeoutFailure(Throwable exception) {
        Throwable cause = exception;
        while (cause != null) {
            if (cause instanceof TimeoutException
                    || cause.getClass().getSimpleName().contains("Timeout")) {
                return true;
            }
            if (cause.getCause() == cause) {
                break;
            }
            cause = cause.getCause();
        }
        return false;
    }

    String timeoutDiagnosticSummary(
            Throwable exception,
            SmtpConfigurationService.RuntimeSettings settings,
            String recipient,
            long deliveryTimeoutSeconds) {
        return diagnosticSummary(exception, settings, recipient)
                + "\nLímite total de envío: " + deliveryTimeoutSeconds + " segundos."
                + "\nServidor: " + settings.host() + ":" + settings.port()
                + "\nConexión/espera inactiva configurada: " + settings.timeoutSeconds() + " segundos."
                + "\nSTARTTLS: " + settings.startTls() + "; TLS directo: " + settings.tls()
                + "; autenticación: " + settings.login() + "."
                + "\nEtapas posibles: conexión, negociación TLS, autenticación SMTP y entrega del mensaje."
                + "\nEl cliente SMTP no informó cuál de esas etapas quedó esperando.";
    }

    String diagnosticSummary(
            Throwable exception, SmtpConfigurationService.RuntimeSettings settings, String recipient) {
        String summary = causeSummary(exception);
        for (String sensitiveValue : new String[]{
                settings.password(), settings.username(), settings.from(), recipient
        }) {
            if (sensitiveValue != null && !sensitiveValue.isBlank()) {
                summary = summary.replace(sensitiveValue, "[redactado]");
            }
        }
        return summary.length() > 1200 ? summary.substring(0, 1200) : summary;
    }

    private String causeSummary(Throwable exception) {
        StringBuilder summary = new StringBuilder();
        Throwable cause = exception;
        while (cause != null) {
            if (!summary.isEmpty()) {
                summary.append(" -> ");
            }
            summary.append(cause.getClass().getSimpleName());
            if (cause.getMessage() != null && !cause.getMessage().isBlank()) {
                summary.append(": ").append(cause.getMessage());
            }
            if (cause.getCause() == cause) {
                break;
            }
            cause = cause.getCause();
        }
        return summary.toString();
    }

    private String htmlEmail(String title, String body) {
        String safeTitle = escapeHtml(title);
        return "<!doctype html><html lang=\"es\"><head><meta charset=\"UTF-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
                + "<title>" + safeTitle + " · JChat</title></head>"
                + "<body style=\"margin:0;padding:0;background:#f3f5fb;color:#1f2937;"
                + "font-family:Arial,Helvetica,sans-serif\">"
                + "<div style=\"display:none;max-height:0;overflow:hidden;opacity:0\">"
                + safeTitle + " - JChat</div>"
                + "<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" "
                + "style=\"background:#f3f5fb;padding:36px 12px\"><tr><td align=\"center\">"
                + "<table role=\"presentation\" width=\"600\" cellpadding=\"0\" cellspacing=\"0\" "
                + "style=\"width:100%;max-width:600px;border-collapse:separate;border-spacing:0\">"
                + "<tr><td style=\"padding:24px 32px;background:#171b34;border-radius:18px 18px 0 0\">"
                + "<table role=\"presentation\" cellpadding=\"0\" cellspacing=\"0\"><tr>"
                + "<td style=\"width:42px;height:42px;border-radius:12px;background:#5145e5;"
                + "color:#ffffff;text-align:center;font-size:15px;font-weight:700;vertical-align:middle\">JC</td>"
                + "<td style=\"padding-left:12px;color:#ffffff;font-size:21px;font-weight:700\">"
                + "JChat<span style=\"color:#a5b4fc\">.</span>"
                + "<div style=\"padding-top:3px;color:#cbd5e1;font-size:11px;font-weight:400\">"
                + "Conversaciones que se sienten cerca</div></td></tr></table></td></tr>"
                + "<tr><td style=\"padding:34px 32px 32px;background:#ffffff\">"
                + "<p style=\"margin:0 0 24px;color:#4f46e5;font-size:11px;font-weight:700;"
                + "letter-spacing:1.8px;text-transform:uppercase\">" + safeTitle + "</p>"
                + body + "</td></tr>"
                + "<tr><td style=\"padding:20px 24px;background:#f8fafc;border-top:1px solid #e8ebf3;"
                + "border-radius:0 0 18px 18px;text-align:center;color:#64748b;font-size:12px;line-height:20px\">"
                + "Mensaje automático de JChat. Por favor, no respondas a este correo.</td></tr>"
                + "</table></td></tr></table></body></html>";
    }

    private String button(String url, String label) {
        String safeUrl = escapeHtml(url);
        return "<table role=\"presentation\" cellpadding=\"0\" cellspacing=\"0\" align=\"center\" "
                + "style=\"margin:26px auto\"><tr><td align=\"center\" bgcolor=\"#5145e5\" "
                + "style=\"border-radius:10px\"><a href=\"" + safeUrl
                + "\" style=\"display:inline-block;padding:15px 24px;border:1px solid #5145e5;"
                + "border-radius:10px;color:#ffffff;font-size:14px;font-weight:700;line-height:20px;"
                + "text-decoration:none\" rel=\"noopener noreferrer\" target=\"_blank\">"
                + escapeHtml(label) + "</a></td></tr></table>"
                + "<p style=\"margin:0;color:#64748b;font-size:12px;line-height:20px\">"
                + "Si el botón no funciona, copia este enlace en tu navegador:</p>"
                + "<p style=\"margin:8px 0 0;word-break:break-all;color:#4f46e5;font-size:12px;line-height:20px\">"
                + "<a href=\"" + safeUrl + "\" style=\"color:#4f46e5;text-decoration:underline\">"
                + safeUrl + "</a></p>";
    }

    private String normalizeFrontendOrigin(String origin) {
        String resolved = origin == null || origin.isBlank()
                ? frontendOrigin.split(",", 2)[0]
                : origin;
        return resolved.trim().replaceAll("/+$", "");
    }

    private String escapeHtml(String value) {
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&#39;");
    }
}
