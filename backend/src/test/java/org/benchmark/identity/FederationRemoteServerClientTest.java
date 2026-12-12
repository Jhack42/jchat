package org.benchmark.identity;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.net.InetAddress;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FederationRemoteServerClientTest {
    @Test
    void verifiesSignedDescriptorAndCanonicalOrigin() throws Exception {
        FederationRemoteServerClient client = client();
        FederationServerProfileService.PublicDescriptor descriptor = signedDescriptor();

        FederationRemoteServerClient.RemoteServer remote = client.verifyDescriptor(descriptor);

        assertEquals(descriptor.descriptor().get("serverId"), remote.serverId());
        assertEquals("http://192.168.1.43:9016", remote.origin().toString());
    }

    @Test
    void rejectsTamperedDescriptor() throws Exception {
        FederationRemoteServerClient client = client();
        FederationServerProfileService.PublicDescriptor valid = signedDescriptor();
        Map<String, Object> changed = new LinkedHashMap<>(valid.descriptor());
        changed.put("origin", "http://192.168.1.44:9016");

        assertThrows(
                FederationRemoteServerClient.RemoteServerException.class,
                () -> client.verifyDescriptor(
                        new FederationServerProfileService.PublicDescriptor(changed, valid.signature())));
    }

    @Test
    void acceptsMultipleOriginsForTheSameSignedServerIdentity() throws Exception {
        FederationRemoteServerClient client = client();
        KeyPair keyPair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        String serverId = UUID.randomUUID().toString();
        var first = client.verifyDescriptor(
                signedDescriptor("https://chat.example.com", serverId, keyPair));
        var second = client.verifyDescriptor(
                signedDescriptor("https://chat.example.net:8443", serverId, keyPair));

        assertEquals(first.serverId(), second.serverId());
        assertEquals(first.keyId(), second.keyId());
        assertEquals("https://chat.example.com", first.origin().toString());
        assertEquals("https://chat.example.net:8443", second.origin().toString());
        assertTrue(java.security.MessageDigest.isEqual(first.publicKey(), second.publicKey()));
    }

    @Test
    void refusesLoopbackTargetsBeforeConnecting() {
        assertThrows(
                FederationRemoteServerClient.RemoteServerException.class,
                () -> client().discover("http://127.0.0.1:9016"));
    }

    @Test
    void autoDetectsHttpsThenHttpForOriginsWithoutScheme() {
        var candidates = FederationRemoteServerClient.originCandidates("192.168.1.43:9016/");

        assertEquals("https://192.168.1.43:9016", candidates.get(0).toString());
        assertEquals("http://192.168.1.43:9016", candidates.get(1).toString());
    }

    @Test
    void allowsPrivateLanAddressesButBlocksLinkLocalMetadataRanges() throws Exception {
        assertFalse(FederationRemoteServerClient.isBlockedAddress(
                InetAddress.getByName("192.168.1.43")));
        assertTrue(FederationRemoteServerClient.isBlockedAddress(
                InetAddress.getByName("169.254.169.254")));
    }

    private FederationRemoteServerClient client() {
        FederationRemoteServerClient client = new FederationRemoteServerClient();
        client.objectMapper = new ObjectMapper();
        return client;
    }

    private FederationServerProfileService.PublicDescriptor signedDescriptor() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("Ed25519");
        KeyPair keyPair = generator.generateKeyPair();
        return signedDescriptor("http://192.168.1.43:9016/", UUID.randomUUID().toString(), keyPair);
    }

    private FederationServerProfileService.PublicDescriptor signedDescriptor(
            String origin,
            String serverId,
            KeyPair keyPair) throws Exception {
        byte[] encodedKey = keyPair.getPublic().getEncoded();
        byte[] rawKey = Arrays.copyOfRange(encodedKey, encodedKey.length - 32, encodedKey.length);
        String keyId = "test-key";
        Map<String, Object> descriptor = new LinkedHashMap<>();
        descriptor.put("schema", "jchat.server-descriptor-v1");
        descriptor.put("serverId", serverId);
        descriptor.put("origin", origin);
        descriptor.put("keyId", keyId);
        descriptor.put("publicKey", IdentityCrypto.encode(rawKey));
        descriptor.put("profile", Map.of(
                "title", "Comunidad de prueba",
                "userCount", 3));
        byte[] canonical = new FederationCanonicalJson(new ObjectMapper()).encode(descriptor);
        Signature signer = Signature.getInstance("Ed25519");
        signer.initSign(keyPair.getPrivate());
        signer.update("JCHAT_SERVER_DESCRIPTOR_V1\n".getBytes(StandardCharsets.UTF_8));
        signer.update(canonical);
        return new FederationServerProfileService.PublicDescriptor(
                descriptor,
                new FederationServerProfileService.DescriptorSignature(
                        "Ed25519", keyId, IdentityCrypto.encode(signer.sign())));
    }
}
