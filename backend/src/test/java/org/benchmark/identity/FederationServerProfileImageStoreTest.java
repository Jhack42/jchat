package org.benchmark.identity;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FederationServerProfileImageStoreTest {
    @Test
    void normalizesJpegIntoTheConfiguredPngFile(@TempDir Path temporaryDirectory) throws Exception {
        FederationServerProfileImageStore store = storeAt(temporaryDirectory);
        BufferedImage source = new BufferedImage(3, 2, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream encoded = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(source, "jpeg", encoded));

        store.saveDataUrl("data:image/jpeg;base64," + Base64.getEncoder().encodeToString(encoded.toByteArray()));

        Path savedImage = temporaryDirectory.resolve(FederationServerProfileImageStore.FILE_NAME);
        assertTrue(Files.isRegularFile(savedImage));
        assertArrayEquals(Files.readAllBytes(savedImage), store.read().orElseThrow());
        BufferedImage normalized = ImageIO.read(savedImage.toFile());
        assertEquals(3, normalized.getWidth());
        assertEquals(2, normalized.getHeight());
    }

    @Test
    void rejectsMismatchedAndInvalidImageData(@TempDir Path temporaryDirectory) {
        FederationServerProfileImageStore store = storeAt(temporaryDirectory);

        FederationServerProfileImageStore.ImageException mismatch = assertThrows(
                FederationServerProfileImageStore.ImageException.class,
                () -> store.saveDataUrl("data:image/png;base64," + Base64.getEncoder()
                        .encodeToString("not an image".getBytes(StandardCharsets.UTF_8))));
        assertEquals(400, mismatch.status());

        FederationServerProfileImageStore.ImageException unsupported = assertThrows(
                FederationServerProfileImageStore.ImageException.class,
                () -> store.saveDataUrl("data:image/svg+xml;base64,PHN2Zy8+"));
        assertEquals(400, unsupported.status());
        assertTrue(store.read().isEmpty());
    }

    @Test
    void restoresTheNormalizedPngFromAConfigurationBackup(@TempDir Path temporaryDirectory) throws Exception {
        FederationServerProfileImageStore sourceStore = storeAt(temporaryDirectory.resolve("source"));
        BufferedImage source = new BufferedImage(3, 2, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream encoded = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(source, "png", encoded));
        sourceStore.saveDataUrl(
                "data:image/png;base64," + Base64.getEncoder().encodeToString(encoded.toByteArray()));

        byte[] backupImage = sourceStore.read().orElseThrow();
        FederationServerProfileImageStore restoredStore = storeAt(temporaryDirectory.resolve("restored"));
        restoredStore.restorePng(backupImage);

        assertArrayEquals(backupImage, restoredStore.read().orElseThrow());
        BufferedImage restored = ImageIO.read(
                temporaryDirectory.resolve("restored")
                        .resolve(FederationServerProfileImageStore.FILE_NAME).toFile());
        assertEquals(3, restored.getWidth());
        assertEquals(2, restored.getHeight());
    }

    private static FederationServerProfileImageStore storeAt(Path directory) {
        FederationServerProfileImageStore store = new FederationServerProfileImageStore();
        store.imageDirectory = directory.toString();
        return store;
    }
}
