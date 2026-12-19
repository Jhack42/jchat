package org.benchmark.controller.login.nextjs;

import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.benchmark.auth.QrLoginService;
import org.benchmark.controller.login.AuthControllerSupport;

import java.util.Map;

@Path("/api/auth/qr")
@Consumes(MediaType.APPLICATION_JSON)
public class QrLoginController {
    @Inject
    QrLoginService qrLoginService;

    @Inject
    AuthControllerSupport support;

    @POST
    @Path("/start")
    public Response start(@Context HttpHeaders headers) {
        QrLoginService.StartedChallenge challenge = qrLoginService.start(
                headers.getHeaderString("X-QR-Device-Name"),
                headers.getHeaderString("X-QR-Browser-Generation"));
        return Response.ok(challenge)
                .header("Cache-Control", "no-store")
                .build();
    }

    @POST
    @Path("/status")
    public Response status(BrowserChallengeRequest request, @Context HttpHeaders headers) {
        Map<String, Object> status = qrLoginService.status(
                request == null ? null : request.challengeId(),
                headers.getHeaderString("X-QR-Poll-Secret"));
        return Response.ok(status).header("Cache-Control", "no-store").build();
    }

    @POST
    @Path("/exchange")
    public Response exchange(BrowserChallengeRequest request, @Context HttpHeaders headers) {
        String token = qrLoginService.exchange(
                request == null ? null : request.challengeId(),
                headers.getHeaderString("X-QR-Poll-Secret"));
        return Response.ok(Map.of("success", true, "message", "Sesión iniciada correctamente"))
                .header("Set-Cookie", support.authCookie(token, AuthControllerSupport.TOKEN_TTL_SECONDS))
                .header("Cache-Control", "no-store")
                .build();
    }

    public record BrowserChallengeRequest(String challengeId) {
    }
}
