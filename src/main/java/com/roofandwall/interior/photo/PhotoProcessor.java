package com.roofandwall.interior.photo;

import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import java.awt.Color;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;

/** 원본 해상도를 유지하면서 사진을 다시 인코딩한다. 위치 · 기기 등 파일 메타데이터는 전달하지 않는다. */
@Component
public class PhotoProcessor {
    private static final int MB = 1024 * 1024;
    private static final int FILE_LIMIT = 10 * MB;
    private static final int BATCH_LIMIT = 30 * MB;
    private static final int PREVIEW_EDGE = 480;

    record Image(String name, String type, int width, int height, byte[] bytes, byte[] thumbnail) {}
    record Batch(List<Image> images, String digest) {}

    public record Reencoded(String type, byte[] bytes) {}

    /** 현장 사진과 동일한 형식·해상도·용량 검사를 거친 단일 이미지. */
    public synchronized Reencoded reencode(MultipartFile file) {
        if (file == null || file.isEmpty() || file.getSize() > FILE_LIMIT)
            throw new IllegalArgumentException("사진은 비어 있지 않은 10MB 이하 파일을 선택해 주세요.");
        try {
            var result = decode(file, file.getBytes());
            return new Reencoded(result.type(), result.bytes());
        } catch (IOException invalid) {
            throw new IllegalArgumentException("읽을 수 없는 사진입니다. JPG 또는 PNG 파일을 확인해 주세요.");
        }
    }

    // 여러 요청에서 고해상도 원본을 동시에 펼쳐 힙이 고갈되지 않게 한다. DB 잠금 전 처리한다.
    synchronized Batch prepare(List<MultipartFile> files, PhotoForm form) {
        var selected = files == null ? List.<MultipartFile>of() : files.stream()
                .filter(file -> !file.isEmpty() || (file.getOriginalFilename() != null && !file.getOriginalFilename().isBlank()))
                .toList();
        if (selected.isEmpty() || selected.size() > 5)
            throw new IllegalArgumentException("한 번에 사진을 1장부터 5장까지 선택해 주세요.");
        if (selected.stream().anyMatch(f -> f.isEmpty() || f.getSize() > FILE_LIMIT)
                || selected.stream().mapToLong(MultipartFile::getSize).sum() > BATCH_LIMIT)
            throw new IllegalArgumentException("빈 파일은 사용할 수 없습니다. 사진 한 장은 10MB, 전체는 30MB까지 등록할 수 있습니다.");

        var images = new ArrayList<Image>();
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            digest.update((form.getRoomName() + "\0" + form.getPhase() + "\0" + form.getNotes() + "\0")
                    .getBytes(StandardCharsets.UTF_8));
            int total = 0;
            for (var file : selected) {
                byte[] raw = file.getBytes();
                var image = decode(file, raw);
                total += image.bytes().length;
                if (total > BATCH_LIMIT)
                    throw new IllegalArgumentException("저장할 이미지가 30MB를 초과합니다. 사진 수를 줄여 주세요.");
                digest.update(image.name().getBytes(StandardCharsets.UTF_8));
                digest.update(ByteBuffer.allocate(4).putInt(raw.length).array());
                digest.update(raw);
                images.add(image);
            }
            return new Batch(images, HexFormat.of().formatHex(digest.digest()));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(unavailable);
        } catch (IOException malformed) {
            throw new IllegalArgumentException("읽을 수 없는 사진이 있습니다. 손상되지 않은 JPG 또는 PNG 파일을 선택해 주세요.");
        }
    }

    private Image decode(MultipartFile file, byte[] raw) throws IOException {
        String name = file.getOriginalFilename() == null ? "" : file.getOriginalFilename().replace('\\', '/');
        name = name.substring(name.lastIndexOf('/') + 1).strip();
        String extension = name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
        boolean jpeg = "image/jpeg".equalsIgnoreCase(file.getContentType()) && ("jpg".equals(extension) || "jpeg".equals(extension));
        boolean png = "image/png".equalsIgnoreCase(file.getContentType()) && "png".equals(extension);
        if ((!jpeg && !png) || name.lastIndexOf('.') < 1 || name.length() > 255 || name.chars().anyMatch(Character::isISOControl))
            throw new IllegalArgumentException("파일 이름과 형식을 확인해 주세요. JPG, JPEG, PNG 사진만 등록할 수 있습니다.");
        if (raw.length < 12 || raw.length > FILE_LIMIT) throw new IOException();
        var header = ByteBuffer.wrap(raw);
        if (jpeg && (header.getShort(0) != (short) 0xffd8 || header.getShort(raw.length - 2) != (short) 0xffd9))
            throw new IOException();
        if (png && (header.getLong(0) != 0x89504e470d0a1a0aL || header.getLong(raw.length - 8) != 0x49454e44ae426082L))
            throw new IOException();
        String format = jpeg ? "jpeg" : "png";
        var reader = ImageIO.getImageReadersByFormatName(format).next();
        try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(raw))) {
            reader.setInput(input, true, true);
            int width = reader.getWidth(0);
            int height = reader.getHeight(0);
            if (width < 1 || height < 1 || width > 8192 || height > 8192 || (long) width * height > 24_000_000)
                throw new IllegalArgumentException("사진은 가로·세로 각 8,192px 이내, 총 2,400만 화소까지 등록할 수 있습니다.");
            BufferedImage source;
            try {
                source = reader.read(0);
            } catch (RuntimeException invalid) {
                throw new IOException(invalid);
            }
            BufferedImage full = jpeg ? orient(source, orientation(header)) : source;
            byte[] data = encode(full, format);
            byte[] small = encode(thumbnail(full), "jpeg");
            if (data.length > FILE_LIMIT || small.length > 512 * 1024)
                throw new IllegalArgumentException("저장할 이미지 크기가 너무 큽니다. 사진 해상도를 낮춰 주세요.");
            return new Image(name, "image/" + format, full.getWidth(), full.getHeight(), data, small);
        } finally {
            reader.dispose();
        }
    }

    private static byte[] encode(BufferedImage image, String format) throws IOException {
        var buffer = new ByteArrayOutputStream();
        try (var output = new MemoryCacheImageOutputStream(buffer)) {
            if (!ImageIO.write(image, format, output)) throw new IOException();
        }
        return buffer.toByteArray();
    }

    private static BufferedImage thumbnail(BufferedImage image) {
        double scale = Math.min(1.0, PREVIEW_EDGE / (double) Math.max(image.getWidth(), image.getHeight()));
        int width = Math.max(1, (int) Math.round(image.getWidth() * scale));
        int height = Math.max(1, (int) Math.round(image.getHeight() * scale));
        var preview = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        var graphics = preview.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            graphics.drawImage(image, 0, 0, width, height, Color.WHITE, null);
        } finally {
            graphics.dispose();
        }
        return preview;
    }

    // JPEG APP1의 EXIF/TIFF 첫 디렉터리에서 방향 태그만 읽는다. 유효 범위 밖의 값은 무시한다.
    private static int orientation(ByteBuffer input) {
        for (int pos = 2; pos + 4 <= input.limit() && input.get(pos) == (byte) 0xff;) {
            int marker = Byte.toUnsignedInt(input.get(pos + 1));
            int length = Short.toUnsignedInt(input.getShort(pos + 2));
            if (marker == 0xda || length < 2 || pos + 2 + length > input.limit()) break;
            if (marker == 0xe1 && length >= 18 && input.getInt(pos + 4) == 0x45786966 && input.getShort(pos + 8) == 0) {
                ByteBuffer tiff = input.slice(pos + 10, length - 8);
                if (tiff.getShort(0) == 0x4949) tiff.order(ByteOrder.LITTLE_ENDIAN);
                else if (tiff.getShort(0) != 0x4d4d) break;
                int offset = tiff.getInt(4);
                if (tiff.getShort(2) != 42 || offset < 8 || offset > tiff.limit() - 2) break;
                int count = Short.toUnsignedInt(tiff.getShort(offset));
                for (int i = 0, at = offset + 2; i < count && at + 12 <= tiff.limit(); i++, at += 12) {
                    if (tiff.getShort(at) == 0x0112 && tiff.getShort(at + 2) == 3 && tiff.getInt(at + 4) == 1)
                        return tiff.getShort(at + 8);
                }
            }
            pos += 2 + length;
        }
        return 1;
    }

    private static BufferedImage orient(BufferedImage source, int direction) {
        int w = source.getWidth(), h = source.getHeight();
        AffineTransform transform = switch (direction) {
            case 2 -> new AffineTransform(-1, 0, 0, 1, w, 0);
            case 3 -> new AffineTransform(-1, 0, 0, -1, w, h);
            case 4 -> new AffineTransform(1, 0, 0, -1, 0, h);
            case 5 -> new AffineTransform(0, 1, 1, 0, 0, 0);
            case 6 -> new AffineTransform(0, 1, -1, 0, h, 0);
            case 7 -> new AffineTransform(0, -1, -1, 0, h, w);
            case 8 -> new AffineTransform(0, -1, 1, 0, 0, w);
            default -> null;
        };
        if (transform == null) return source;
        var result = new BufferedImage(direction >= 5 ? h : w, direction >= 5 ? w : h, BufferedImage.TYPE_3BYTE_BGR);
        var graphics = result.createGraphics();
        try {
            graphics.drawImage(source, transform, null);
        } finally {
            graphics.dispose();
        }
        return result;
    }
}
