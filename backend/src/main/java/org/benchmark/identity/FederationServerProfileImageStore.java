package org.benchmark.identity;

import jakarta.enterprise.context.ApplicationScoped;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

@ApplicationScoped
public class FederationServerProfileImageStore {
    public static final String FILE_NAME = "server-profile.png";
    private static final String FILE_PREFIX = "server-profile.";
    private static final int MAX_INPUT_BYTES = 2 * 1024 * 1024;
    private static final long MAX_IMAGE_PIXELS = 4_194_304L;
    private static final int MAX_OUTPUT_BYTES = 12 * 1024 * 1024;
    private static final String BASE64_SEPARATOR = ";base64,";
    private static final Map<String, String> DATA_URL_FORMATS = Map.of(
            "image/png", "png",
            "image/jpeg", "jpeg",
            "image/jpg", "jpeg",
            "image/gif", "gif",
            "image/bmp", "bmp",
            "image/x-ms-bmp", "bmp",
            "image/tiff", "tiff",
            "image/tif", "tiff");
    private static final String SUPPORTED_FORMATS = "PNG, JPEG, GIF, BMP o TIFF.";

    @ConfigProperty(
            name = "federation.server-profile.image-directory",
            defaultValue = "src/main/resources/META-INF/resources/img")
    String imageDirectory;

    public static final class ImageException extends RuntimeException {
        private final int status;

        public ImageException(int status, String message) {
            super(message);
            this.status = status;
        }

        public int status() {
            return status;
        }
    }

    public void saveDataUrl(String value) {
        if (value == null) {
            throw new ImageException(400, "Selecciona una imagen compatible.");
        }
        int separatorIndex = value.indexOf(BASE64_SEPARATOR);
        if (!value.startsWith("data:image/") || separatorIndex < 0) {
            throw new ImageException(400, "La imagen debe ser " + SUPPORTED_FORMATS);
        }
        String mimeType = value.substring("data:".length(), separatorIndex).toLowerCase(Locale.ROOT);
        String expectedFormat = DATA_URL_FORMATS.get(mimeType);
        if (expectedFormat == null) {
            throw new ImageException(400, "La imagen debe ser " + SUPPORTED_FORMATS);
        }
        String prefix = value.substring(0, separatorIndex + BASE64_SEPARATOR.length());
        int maxEncodedLength = ((MAX_INPUT_BYTES + 2) / 3) * 4;
        if (value.length() > prefix.length() + maxEncodedLength) {
            throw new ImageException(413, "La imagen no puede superar 2 MB.");
        }

        byte[] source;
        try {
            source = java.util.Base64.getDecoder().decode(value.substring(prefix.length()));
        } catch (IllegalArgumentException exception) {
            throw new ImageException(400, "El contenido de la imagen no es válido.");
        }
        if (source.length == 0 || source.length > MAX_INPUT_BYTES) {
            throw new ImageException(413, "La imagen no puede superar 2 MB.");
        }

        writeNormalized(normalize(source, expectedFormat));
    }

    public void restoreImage(byte[] source) {
        if (source == null || source.length == 0 || source.length > MAX_OUTPUT_BYTES) {
            throw new ImageException(413, "La imagen restaurada del servidor excede el tamaño permitido.");
        }
        writeNormalized(normalize(source, null));
    }

    private void writeNormalized(byte[] normalized) {
        Path directory = resolvedDirectory();
        Path target = directory.resolve(FILE_NAME);
        Path temporary = null;
        try {
            Files.createDirectories(directory);
            temporary = Files.createTempFile(directory, "server-profile-", ".png");
            Files.write(temporary, normalized);
            try {
                Files.move(
                        temporary,
                        target,
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException exception) {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
            }
            deleteAlternateImages(directory, target);
        } catch (IOException exception) {
            throw new ImageException(500, "No se pudo guardar la imagen del servidor.");
        } finally {
            if (temporary != null) {
                try {
                    Files.deleteIfExists(temporary);
                } catch (IOException exception) {
                    throw new ImageException(500, "No se pudo limpiar el archivo temporal de la imagen.");
                }
            }
        }
    }

    public Optional<byte[]> read() {
        Optional<Path> image = findExistingImage();
        if (image.isEmpty()) return Optional.empty();
        try {
            long size = Files.size(image.get());
            if (size <= 0 || size > MAX_OUTPUT_BYTES) {
                throw new ImageException(500, "La imagen guardada del servidor no es válida.");
            }
            return Optional.of(normalize(Files.readAllBytes(image.get()), null));
        } catch (IOException exception) {
            throw new ImageException(500, "No se pudo leer la imagen del servidor.");
        }
    }

    public boolean hasImage() {
        return findExistingImage().isPresent();
    }

    public void delete() {
        Path directory = resolvedDirectory();
        if (!Files.isDirectory(directory)) return;
        ArrayList<Path> images;
        try (Stream<Path> paths = Files.list(directory)) {
            images = paths
                    .filter(path -> path.getFileName().toString().startsWith(FILE_PREFIX))
                    .filter(path -> path.getFileName().toString().length() > FILE_PREFIX.length())
                    .filter(path -> Files.isRegularFile(path, java.nio.file.LinkOption.NOFOLLOW_LINKS))
                    .collect(java.util.stream.Collectors.toCollection(ArrayList::new));
        } catch (IOException exception) {
            throw new ImageException(500, "No se pudo eliminar la imagen anterior del servidor.");
        }
        try {
            for (Path image : images) Files.deleteIfExists(image);
        } catch (IOException exception) {
            throw new ImageException(500, "No se pudo eliminar la imagen anterior del servidor.");
        }
    }

    private Optional<Path> findExistingImage() {
        Path directory = resolvedDirectory();
        if (!Files.isDirectory(directory)) return Optional.empty();
        try (Stream<Path> paths = Files.list(directory)) {
            ArrayList<Path> candidates = paths
                    .filter(path -> path.getFileName().toString().startsWith(FILE_PREFIX))
                    .filter(path -> path.getFileName().toString().length() > FILE_PREFIX.length())
                    .filter(path -> Files.isRegularFile(path, java.nio.file.LinkOption.NOFOLLOW_LINKS))
                    .collect(java.util.stream.Collectors.toCollection(ArrayList::new));
            Path newest = null;
            FileTime newestModified = null;
            for (Path candidate : candidates) {
                FileTime modified = Files.getLastModifiedTime(
                        candidate, java.nio.file.LinkOption.NOFOLLOW_LINKS);
                if (newestModified == null || modified.compareTo(newestModified) > 0) {
                    newest = candidate;
                    newestModified = modified;
                }
            }
            return Optional.ofNullable(newest);
        } catch (IOException exception) {
            throw new ImageException(500, "No se pudo localizar la imagen del servidor.");
        }
    }

    private void deleteAlternateImages(Path directory, Path target) {
        ArrayList<Path> alternates;
        try (Stream<Path> paths = Files.list(directory)) {
            alternates = paths
                    .filter(candidate -> !candidate.equals(target))
                    .filter(candidate -> candidate.getFileName().toString().startsWith(FILE_PREFIX))
                    .filter(candidate -> Files.isRegularFile(candidate, java.nio.file.LinkOption.NOFOLLOW_LINKS))
                    .collect(java.util.stream.Collectors.toCollection(ArrayList::new));
        } catch (IOException exception) {
            throw new ImageException(500, "No se pudo eliminar la imagen anterior del servidor.");
        }
        try {
            for (Path path : alternates) Files.deleteIfExists(path);
        } catch (IOException exception) {
            throw new ImageException(500, "No se pudo eliminar la imagen anterior del servidor.");
        }
    }

    private Path resolvedDirectory() {
        Path configured = Path.of(imageDirectory);
        if (configured.isAbsolute()) return configured.normalize();
        Path workingDirectory = Path.of("").toAbsolutePath().normalize();
        Path currentDirectoryPath = workingDirectory.resolve(configured).normalize();
        Path currentParent = currentDirectoryPath.getParent();
        if (currentParent != null && Files.isDirectory(currentParent)) return currentDirectoryPath;
        Path repositoryRelativePath = workingDirectory.resolve("backend").resolve(configured).normalize();
        Path repositoryParent = repositoryRelativePath.getParent();
        if (repositoryParent != null && Files.isDirectory(repositoryParent)) return repositoryRelativePath;
        return currentDirectoryPath;
    }

    private static byte[] normalize(byte[] source, String expectedFormat) {
        try (ImageInputStream imageInput = ImageIO.createImageInputStream(new ByteArrayInputStream(source))) {
            if (imageInput == null) {
                throw new ImageException(400, "El archivo no contiene una imagen válida.");
            }
            Iterator<ImageReader> readers = ImageIO.getImageReaders(imageInput);
            if (!readers.hasNext()) {
                throw new ImageException(400, "El archivo no contiene una imagen compatible válida.");
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(imageInput, true, true);
                String actualFormat = reader.getFormatName().toLowerCase(Locale.ROOT);
                if (expectedFormat != null && !matchesExpectedFormat(expectedFormat, actualFormat)) {
                    throw new ImageException(400, "El formato del archivo no coincide con su contenido.");
                }
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                if (width <= 0 || height <= 0 || (long) width * height > MAX_IMAGE_PIXELS) {
                    throw new ImageException(400, "La imagen no puede superar 4 megapíxeles.");
                }
                BufferedImage decoded = reader.read(0);
                if (decoded == null) {
                    throw new ImageException(400, "No se pudo decodificar la imagen.");
                }
                try (ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                    if (!ImageIO.write(decoded, "png", output)) {
                        throw new ImageException(500, "No se pudo convertir la imagen a PNG.");
                    }
                    byte[] normalized = output.toByteArray();
                    if (normalized.length > MAX_OUTPUT_BYTES) {
                        throw new ImageException(413, "La imagen convertida es demasiado grande.");
                    }
                    return normalized;
                }
            } finally {
                reader.dispose();
            }
        } catch (IOException exception) {
            throw new ImageException(400, "No se pudo leer una imagen compatible.");
        }
    }

    private static boolean matchesExpectedFormat(String expectedFormat, String actualFormat) {
        return expectedFormat.equals(actualFormat)
                || ("jpeg".equals(expectedFormat) && "jpg".equals(actualFormat))
                || ("tiff".equals(expectedFormat) && "tif".equals(actualFormat));
    }
}
