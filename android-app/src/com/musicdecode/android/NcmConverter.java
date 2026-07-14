package com.musicdecode.android;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;

final class NcmConverter {
    private static final byte[] CORE_KEY = "hzHRAmso5kInbaxW".getBytes(StandardCharsets.UTF_8);
    private static final byte[] MODIFY_KEY = "#14ljk_!\\]&0U<'(".getBytes(StandardCharsets.UTF_8);
    private static final int BUFFER_SIZE = 0x8000;

    private NcmConverter() {
    }

    static final class Result {
        final String outputName;

        Result(String outputName) {
            this.outputName = outputName;
        }
    }

    static Result convert(Context context, Uri inputUri, Uri outputTreeUri) throws Exception {
        try (InputStream rawInput = context.getContentResolver().openInputStream(inputUri)) {
            if (rawInput == null) {
                throw new IOException("无法打开输入文件");
            }

            BufferedInputStream input = new BufferedInputStream(rawInput);
            NcmState state = readHeaderAndBuildState(input);

            byte[] buffer = new byte[BUFFER_SIZE];
            int read = input.read(buffer);
            if (read <= 0) {
                throw new IOException("音频数据为空");
            }

            decryptAudioChunk(buffer, read, state.keyBox);
            String extension = isMp3(buffer, read) ? "mp3" : "flac";
            String outputName = buildOutputName(context, inputUri, state.metadata, extension);
            String mimeType = extension.equals("mp3") ? "audio/mpeg" : "audio/flac";
            Uri outputUri = createOutputDocument(context, outputTreeUri, mimeType, outputName);

            OutputStream output = context.getContentResolver().openOutputStream(outputUri);
            try {
                if (output == null) {
                    throw new IOException("无法创建输出文件");
                }

                if (extension.equals("mp3")) {
                    byte[] id3 = buildId3v2Tag(state.metadata, state.coverData);
                    if (id3.length > 0) {
                        output.write(id3);
                    }
                }

                if (extension.equals("flac")) {
                    ByteArrayOutputStream audioData = new ByteArrayOutputStream();
                    audioData.write(buffer, 0, read);
                    while ((read = input.read(buffer)) != -1) {
                        decryptAudioChunk(buffer, read, state.keyBox);
                        audioData.write(buffer, 0, read);
                    }
                    output.write(rewriteFlacMetadata(audioData.toByteArray(), state.metadata, state.coverData));
                } else {
                    output.write(buffer, 0, read);
                    while ((read = input.read(buffer)) != -1) {
                        decryptAudioChunk(buffer, read, state.keyBox);
                        output.write(buffer, 0, read);
                    }
                }
            } finally {
                if (output != null) {
                    output.close();
                }
            }

            return new Result(outputName);
        }
    }

    static String getDisplayName(Context context, Uri uri) {
        try (Cursor cursor = context.getContentResolver().query(uri, null, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (index >= 0) {
                    String name = cursor.getString(index);
                    if (name != null && !name.trim().isEmpty()) {
                        return name;
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return "unknown.ncm";
    }

    private static NcmState readHeaderAndBuildState(InputStream input) throws Exception {
        byte[] magic = readBytes(input, 8);
        if (magic[0] != 'C' || magic[1] != 'T' || magic[2] != 'E' || magic[3] != 'N'
                || magic[4] != 'F' || magic[5] != 'D' || magic[6] != 'A' || magic[7] != 'M') {
            throw new IOException("不是有效的 ncm 文件");
        }

        skipFully(input, 2);
        byte[] keyData = readBytes(input, readIntLe(input));
        xor(keyData, 0x64);

        byte[] decryptedKey = aesDecrypt(CORE_KEY, keyData);
        byte[] key = new byte[decryptedKey.length - 17];
        System.arraycopy(decryptedKey, 17, key, 0, key.length);

        Metadata metadata = null;
        int metadataLength = readIntLe(input);
        if (metadataLength > 0) {
            byte[] metadataData = readBytes(input, metadataLength);
            xor(metadataData, 0x63);
            metadata = readMetadata(metadataData);
        }

        skipFully(input, 5);
        int coverFrameLength = readIntLe(input);
        int coverLength = readIntLe(input);
        byte[] coverData = null;
        if (coverLength > 0) {
            coverData = readBytes(input, coverLength);
        }
        if (coverFrameLength > coverLength) {
            skipFully(input, coverFrameLength - coverLength);
        }

        return new NcmState(buildKeyBox(key), metadata, coverData);
    }

    private static Metadata readMetadata(byte[] metadataData) {
        try {
            if (metadataData.length <= 22) {
                return null;
            }

            String base64 = new String(metadataData, 22, metadataData.length - 22, StandardCharsets.UTF_8);
            byte[] encrypted = Base64.decode(base64, Base64.DEFAULT);
            byte[] decrypted = aesDecrypt(MODIFY_KEY, encrypted);
            String json = new String(decrypted, StandardCharsets.UTF_8);
            if (json.startsWith("music:")) {
                json = json.substring(6);
            }

            JSONObject object = new JSONObject(json);
            Metadata metadata = new Metadata();
            metadata.name = object.optString("musicName", "");
            metadata.album = object.optString("album", "");
            metadata.format = object.optString("format", "");

            JSONArray artists = object.optJSONArray("artist");
            if (artists != null) {
                StringBuilder artistText = new StringBuilder();
                for (int i = 0; i < artists.length(); i++) {
                    JSONArray artist = artists.optJSONArray(i);
                    if (artist != null && artist.length() > 0) {
                        if (artistText.length() > 0) {
                            artistText.append("/");
                        }
                        artistText.append(artist.optString(0));
                    }
                }
                metadata.artist = artistText.toString();
            }
            return metadata;
        } catch (Exception ignored) {
            return null;
        }
    }

    private static byte[] aesDecrypt(byte[] key, byte[] data) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/ECB/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"));
        byte[] decrypted = cipher.doFinal(data);
        if (decrypted.length == 0) {
            return decrypted;
        }

        int padding = decrypted[decrypted.length - 1] & 0xff;
        if (padding > 0 && padding <= 16 && padding <= decrypted.length) {
            byte[] unpadded = new byte[decrypted.length - padding];
            System.arraycopy(decrypted, 0, unpadded, 0, unpadded.length);
            return unpadded;
        }
        return decrypted;
    }

    private static byte[] buildKeyBox(byte[] key) {
        byte[] keyBox = new byte[256];
        for (int i = 0; i < 256; i++) {
            keyBox[i] = (byte) i;
        }

        int lastByte = 0;
        int keyOffset = 0;
        for (int i = 0; i < 256; i++) {
            int swap = keyBox[i] & 0xff;
            int c = (swap + lastByte + (key[keyOffset++] & 0xff)) & 0xff;
            if (keyOffset >= key.length) {
                keyOffset = 0;
            }
            keyBox[i] = keyBox[c];
            keyBox[c] = (byte) swap;
            lastByte = c;
        }
        return keyBox;
    }

    private static void decryptAudioChunk(byte[] buffer, int length, byte[] keyBox) {
        for (int i = 0; i < length; i++) {
            int j = (i + 1) & 0xff;
            int key = keyBox[(keyBox[j] + keyBox[(keyBox[j] + j) & 0xff]) & 0xff] & 0xff;
            buffer[i] = (byte) ((buffer[i] & 0xff) ^ key);
        }
    }

    private static boolean isMp3(byte[] buffer, int length) {
        return length >= 3 && buffer[0] == 'I' && buffer[1] == 'D' && buffer[2] == '3';
    }

    private static byte[] buildId3v2Tag(Metadata metadata, byte[] coverData) throws IOException {
        ByteArrayOutputStream frames = new ByteArrayOutputStream();
        if (metadata != null) {
            writeTextFrame(frames, "TIT2", metadata.name);
            writeTextFrame(frames, "TPE1", metadata.artist);
            writeTextFrame(frames, "TALB", metadata.album);
        }

        if (coverData != null && coverData.length > 0) {
            writeApicFrame(frames, coverData);
        }

        byte[] frameBytes = frames.toByteArray();
        if (frameBytes.length == 0) {
            return new byte[0];
        }

        ByteArrayOutputStream tag = new ByteArrayOutputStream();
        tag.write(new byte[]{'I', 'D', '3', 4, 0, 0});
        tag.write(toSynchsafe(frameBytes.length));
        tag.write(frameBytes);
        return tag.toByteArray();
    }

    private static void writeTextFrame(ByteArrayOutputStream output, String frameId, String value) throws IOException {
        if (value == null || value.trim().isEmpty()) {
            return;
        }

        byte[] text = value.trim().getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream content = new ByteArrayOutputStream();
        content.write(3);
        content.write(text);
        writeId3Frame(output, frameId, content.toByteArray());
    }

    private static void writeApicFrame(ByteArrayOutputStream output, byte[] coverData) throws IOException {
        ByteArrayOutputStream content = new ByteArrayOutputStream();
        content.write(3);
        content.write(getImageMimeType(coverData).getBytes(StandardCharsets.ISO_8859_1));
        content.write(0);
        content.write(3);
        content.write(0);
        content.write(coverData);
        writeId3Frame(output, "APIC", content.toByteArray());
    }

    private static void writeId3Frame(ByteArrayOutputStream output, String frameId, byte[] content) throws IOException {
        output.write(frameId.getBytes(StandardCharsets.ISO_8859_1));
        output.write(intToBytes(content.length));
        output.write(new byte[]{0, 0});
        output.write(content);
    }

    private static byte[] toSynchsafe(int value) {
        return new byte[]{
                (byte) ((value >> 21) & 0x7f),
                (byte) ((value >> 14) & 0x7f),
                (byte) ((value >> 7) & 0x7f),
                (byte) (value & 0x7f)
        };
    }

    private static byte[] rewriteFlacMetadata(byte[] flacData, Metadata metadata, byte[] coverData) throws IOException {
        if (flacData.length < 4 || flacData[0] != 'f' || flacData[1] != 'L' || flacData[2] != 'a' || flacData[3] != 'C') {
            return flacData;
        }

        int offset = 4;
        byte[] streamInfoBlock = null;
        while (offset + 4 <= flacData.length) {
            int header = flacData[offset] & 0xff;
            int type = header & 0x7f;
            int length = ((flacData[offset + 1] & 0xff) << 16)
                    | ((flacData[offset + 2] & 0xff) << 8)
                    | (flacData[offset + 3] & 0xff);
            if (offset + 4 + length > flacData.length) {
                return flacData;
            }

            if (type == 0 && streamInfoBlock == null) {
                streamInfoBlock = Arrays.copyOfRange(flacData, offset + 4, offset + 4 + length);
            }

            offset += 4 + length;
            if ((header & 0x80) != 0) {
                break;
            }
        }

        if (streamInfoBlock == null) {
            return flacData;
        }

        ByteArrayOutputStream output = new ByteArrayOutputStream();
        output.write("fLaC".getBytes(StandardCharsets.ISO_8859_1));
        writeFlacMetadataBlock(output, 0, false, streamInfoBlock);

        byte[] comments = buildVorbisCommentBlock(metadata);
        if (comments.length > 0) {
            writeFlacMetadataBlock(output, 4, false, comments);
        }

        byte[] picture = buildFlacPictureBlock(coverData);
        if (picture.length > 0) {
            writeFlacMetadataBlock(output, 6, false, picture);
        }

        writeFlacMetadataBlock(output, 1, true, new byte[0]);
        output.write(flacData, offset, flacData.length - offset);
        return output.toByteArray();
    }

    private static byte[] buildFlacMetadata(Metadata metadata, byte[] coverData) throws IOException {
        ByteArrayOutputStream blocks = new ByteArrayOutputStream();
        byte[] comments = buildVorbisCommentBlock(metadata);
        if (comments.length > 0) {
            writeFlacMetadataBlock(blocks, 4, false, comments);
        }

        byte[] picture = buildFlacPictureBlock(coverData);
        if (picture.length > 0) {
            writeFlacMetadataBlock(blocks, 6, true, picture);
        }

        byte[] blockBytes = blocks.toByteArray();
        if (blockBytes.length == 0) {
            return new byte[0];
        }

        ByteArrayOutputStream footer = new ByteArrayOutputStream();
        footer.write("fLaC".getBytes(StandardCharsets.ISO_8859_1));
        footer.write(blockBytes);
        return footer.toByteArray();
    }

    private static byte[] buildVorbisCommentBlock(Metadata metadata) throws IOException {
        if (metadata == null) {
            return new byte[0];
        }

        ByteArrayOutputStream comments = new ByteArrayOutputStream();
        byte[][] entries = buildVorbisEntries(metadata);
        if (entries.length == 0) {
            return new byte[0];
        }

        byte[] vendor = "music_decode-android".getBytes(StandardCharsets.UTF_8);
        writeIntLe(comments, vendor.length);
        comments.write(vendor);
        writeIntLe(comments, entries.length);
        for (byte[] entry : entries) {
            writeIntLe(comments, entry.length);
            comments.write(entry);
        }
        return comments.toByteArray();
    }

    private static byte[][] buildVorbisEntries(Metadata metadata) {
        byte[][] values = new byte[3][];
        int count = 0;
        if (metadata.name != null && !metadata.name.trim().isEmpty()) {
            values[count++] = ("TITLE=" + metadata.name.trim()).getBytes(StandardCharsets.UTF_8);
        }
        if (metadata.artist != null && !metadata.artist.trim().isEmpty()) {
            values[count++] = ("ARTIST=" + metadata.artist.trim()).getBytes(StandardCharsets.UTF_8);
        }
        if (metadata.album != null && !metadata.album.trim().isEmpty()) {
            values[count++] = ("ALBUM=" + metadata.album.trim()).getBytes(StandardCharsets.UTF_8);
        }
        return Arrays.copyOf(values, count);
    }

    private static byte[] buildFlacPictureBlock(byte[] coverData) throws IOException {
        if (coverData == null || coverData.length == 0) {
            return new byte[0];
        }

        byte[] mimeType = getImageMimeType(coverData).getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream picture = new ByteArrayOutputStream();
        picture.write(intToBytes(3));
        picture.write(intToBytes(mimeType.length));
        picture.write(mimeType);
        picture.write(intToBytes(0));
        picture.write(intToBytes(0));
        picture.write(intToBytes(0));
        picture.write(intToBytes(0));
        picture.write(intToBytes(0));
        picture.write(intToBytes(coverData.length));
        picture.write(coverData);
        return picture.toByteArray();
    }

    private static void writeFlacMetadataBlock(ByteArrayOutputStream output, int type, boolean last, byte[] payload)
            throws IOException {
        output.write((last ? 0x80 : 0) | (type & 0x7f));
        output.write((payload.length >> 16) & 0xff);
        output.write((payload.length >> 8) & 0xff);
        output.write(payload.length & 0xff);
        output.write(payload);
    }

    private static String getImageMimeType(byte[] data) {
        if (data.length >= 8
                && (data[0] & 0xff) == 0x89
                && data[1] == 0x50
                && data[2] == 0x4e
                && data[3] == 0x47) {
            return "image/png";
        }
        return "image/jpeg";
    }

    private static byte[] intToBytes(int value) {
        return new byte[]{
                (byte) ((value >> 24) & 0xff),
                (byte) ((value >> 16) & 0xff),
                (byte) ((value >> 8) & 0xff),
                (byte) (value & 0xff)
        };
    }

    private static void writeIntLe(ByteArrayOutputStream output, int value) throws IOException {
        output.write(value & 0xff);
        output.write((value >> 8) & 0xff);
        output.write((value >> 16) & 0xff);
        output.write((value >> 24) & 0xff);
    }

    private static Uri createOutputDocument(Context context, Uri treeUri, String mimeType, String displayName)
            throws IOException {
        Uri treeDocumentUri = DocumentsContract.buildDocumentUriUsingTree(
                treeUri,
                DocumentsContract.getTreeDocumentId(treeUri)
        );
        Uri outputUri = DocumentsContract.createDocument(
                context.getContentResolver(),
                treeDocumentUri,
                mimeType,
                displayName
        );
        if (outputUri == null) {
            throw new IOException("创建输出文件失败");
        }
        return outputUri;
    }

    private static String buildOutputName(Context context, Uri inputUri, Metadata metadata, String extension) {
        String baseName = stripExtension(getDisplayName(context, inputUri));
        if (metadata != null && metadata.name != null && !metadata.name.trim().isEmpty()) {
            baseName = metadata.name.trim();
            if (metadata.artist != null && !metadata.artist.trim().isEmpty()) {
                baseName += " - " + metadata.artist.trim();
            }
        }
        return sanitizeFileName(baseName) + "." + extension;
    }

    private static String stripExtension(String name) {
        int dot = name.lastIndexOf('.');
        return dot <= 0 ? name : name.substring(0, dot);
    }

    private static String sanitizeFileName(String name) {
        String sanitized = name.replaceAll("[\\\\/:*?\"<>|]", "_").trim();
        if (sanitized.isEmpty()) {
            return "output";
        }
        return sanitized;
    }

    private static int readIntLe(InputStream input) throws IOException {
        byte[] bytes = readBytes(input, 4);
        return (bytes[0] & 0xff)
                | ((bytes[1] & 0xff) << 8)
                | ((bytes[2] & 0xff) << 16)
                | ((bytes[3] & 0xff) << 24);
    }

    private static byte[] readBytes(InputStream input, int length) throws IOException {
        if (length < 0) {
            throw new IOException("文件数据长度异常");
        }
        byte[] data = new byte[length];
        int offset = 0;
        while (offset < length) {
            int read = input.read(data, offset, length - offset);
            if (read < 0) {
                throw new EOFException("文件数据不完整");
            }
            offset += read;
        }
        return data;
    }

    private static void skipFully(InputStream input, int length) throws IOException {
        int remaining = length;
        while (remaining > 0) {
            long skipped = input.skip(remaining);
            if (skipped <= 0) {
                if (input.read() == -1) {
                    throw new EOFException("文件数据不完整");
                }
                skipped = 1;
            }
            remaining -= skipped;
        }
    }

    private static void xor(byte[] data, int value) {
        for (int i = 0; i < data.length; i++) {
            data[i] = (byte) ((data[i] & 0xff) ^ value);
        }
    }

    private static final class NcmState {
        final byte[] keyBox;
        final Metadata metadata;
        final byte[] coverData;

        NcmState(byte[] keyBox, Metadata metadata, byte[] coverData) {
            this.keyBox = keyBox;
            this.metadata = metadata;
            this.coverData = coverData;
        }
    }

    private static final class Metadata {
        String name;
        String artist;
        String album;
        String format;
    }
}
