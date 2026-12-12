package org.benchmark.controller.admin;

import io.smallrye.common.annotation.Blocking;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.benchmark.auth.AuthService;
import org.benchmark.auth.UserAccount;
import org.benchmark.backup.ConfigurationBackupCrypto;
import org.benchmark.backup.ConfigurationBackupService;
import org.benchmark.controller.login.AuthControllerSupport;
import org.benchmark.identity.FederationServerProfileImageStore;

import java.util.Map;
import java.util.Optional;

@Path("/api/admin/configuration-backup")
@Produces(MediaType.APPLICATION_JSON)
public class ConfigurationBackupAdminResource {
    @Inject
    AuthService auth;

    @Inject
    AuthControllerSupport authSupport;

    @Inject
    ConfigurationBackupService backups;

    public record ExportRequest(String password, boolean includeSigningKey) {
    }

    public record ImportRequest(ConfigurationBackupCrypto.EncryptedArchive archive, String password) {
    }

    private record Authorization(UserAccount administrator, Response error) {
    }

    @POST
    @Path("/export")
    @Consumes(MediaType.APPLICATION_JSON)
    @Blocking
    public Response export(ExportRequest request, @Context HttpHeaders headers) {
        Authorization authorization = authorize(headers);
        if (authorization.error() != null) return authorization.error();
        if (headers.getLength() > 90L * 1024 * 1024) {
            return authSupport.error(413, "El archivo de respaldo supera el tamaño permitido.");
        }
        if (request == null) return authSupport.error(400, "Indica la contraseña para cifrar el respaldo.");
        try {
            ConfigurationBackupCrypto.EncryptedArchive archive =
                    backups.exportBackup(request.password(), request.includeSigningKey());
            return Response.ok(archive)
                    .header("Content-Disposition", "attachment; filename=\"jchat-configuracion.jchatbackup\"")
                    .header("Cache-Control", "no-store")
                    .build();
        } catch (ConfigurationBackupCrypto.BackupException exception) {
            return authSupport.error(exception.status(), exception.getMessage());
        } catch (FederationServerProfileImageStore.ImageException exception) {
            return authSupport.error(exception.status(), exception.getMessage());
        } catch (IllegalArgumentException | IllegalStateException exception) {
            return authSupport.error(500, exception.getMessage() == null
                    ? "No se pudo exportar la configuración."
                    : exception.getMessage());
        }
    }

    @POST
    @Path("/import")
    @Consumes(MediaType.APPLICATION_JSON)
    @Blocking
    public Response importBackup(ImportRequest request, @Context HttpHeaders headers) {
        Authorization authorization = authorize(headers);
        if (authorization.error() != null) return authorization.error();
        if (headers.getLength() > 90L * 1024 * 1024) {
            return authSupport.error(413, "El archivo de respaldo supera el tamaño permitido.");
        }
        if (request == null) return authSupport.error(400, "Selecciona un respaldo y escribe su contraseña.");
        try {
            ConfigurationBackupService.ImportSummary summary =
                    backups.importBackup(request.archive(), request.password(), authorization.administrator().id);
            return Response.ok(Map.of(
                            "success", true,
                            "message", summary.message(),
                            "importedUsers", summary.importedUsers(),
                            "administratorLinked", summary.administratorLinked(),
                            "signingKeyRestored", summary.signingKeyRestored(),
                            "renamedUsernames", summary.renamedUsernames()))
                    .header("Cache-Control", "no-store")
                    .build();
        } catch (ConfigurationBackupCrypto.BackupException exception) {
            return authSupport.error(exception.status(), exception.getMessage());
        } catch (FederationServerProfileImageStore.ImageException exception) {
            return authSupport.error(exception.status(), exception.getMessage());
        } catch (IllegalArgumentException | IllegalStateException exception) {
            return authSupport.error(500, exception.getMessage() == null
                    ? "No se pudo importar la configuración."
                    : exception.getMessage());
        }
    }

    private Authorization authorize(HttpHeaders headers) {
        Optional<UserAccount> current = auth.currentUser(authSupport.tokenFrom(headers));
        if (current.isEmpty()) {
            return new Authorization(null,
                    authSupport.error(401, "Debes iniciar sesión para administrar respaldos."));
        }
        if (!auth.isAdministrator(current.get().id)) {
            return new Authorization(null,
                    authSupport.error(403, "Solo un administrador puede importar o exportar configuración."));
        }
        return new Authorization(current.get(), null);
    }
}
