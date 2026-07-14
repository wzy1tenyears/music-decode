package com.musicdecode.android;

import android.content.Context;
import android.net.Uri;
import android.provider.DocumentsContract;

import org.tukaani.xz.XZInputStream;

import java.io.BufferedInputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.util.Locale;

final class AudioConverter {
    private static final byte[] KGM_HEADER = {
            0x7c, (byte) 0xd5, 0x32, (byte) 0xeb, (byte) 0x86, 0x02, 0x7f, 0x4b,
            (byte) 0xa8, (byte) 0xaf, (byte) 0xa6, (byte) 0x8e, 0x0f, (byte) 0xf9, (byte) 0x91, (byte) 0xe4
    };
    private static final byte[] VPR_HEADER = {
            0x05, 0x28, (byte) 0xbc, (byte) 0x96, (byte) 0xe9, (byte) 0xe4, 0x5a, 0x43,
            (byte) 0x91, (byte) 0xaa, (byte) 0xbd, (byte) 0xd0, 0x7a, (byte) 0xf5, 0x36, 0x31
    };
    private static final byte[] KGM_KEY = {
            0x2a, (byte) 0xd6, 0x01, 0x3b, 0x64, (byte) 0xf9, (byte) 0x9f, 0x01, (byte) 0x8c,
            (byte) 0xa6, 0x49, (byte) 0xe5, (byte) 0xf0, 0x5d, 0x3f, (byte) 0xa7, 0x2b
    };
    private static final byte[] VPR_KEY = {
            0x05, 0x28, (byte) 0xbc, (byte) 0x96, (byte) 0xe9, (byte) 0xe4, 0x5a, 0x43, (byte) 0x91,
            (byte) 0xaa, (byte) 0xbd, (byte) 0xd0, 0x7a, (byte) 0xf5, 0x36, 0x31, 0x00
    };
    private static final long KGM_MASK_SIZE = 81979061L;
    private static final Object MASK_LOCK = new Object();
    private static volatile MappedByteBuffer cachedMask;

    private AudioConverter() {
    }

    enum Format {
        NCM,
        QMC_MP3,
        QMC_FLAC,
        QMC_OGG,
        KGM,
        VPR,
        KGG,
        UNSUPPORTED
    }

    static final class Result {
        final String outputName;
        final String formatName;

        Result(String outputName, String formatName) {
            this.outputName = outputName;
            this.formatName = formatName;
        }
    }

    static Result convert(Context context, Uri inputUri, Uri outputTreeUri) throws Exception {
        String displayName = NcmConverter.getDisplayName(context, inputUri);
        Format format = detectFormat(context, inputUri, displayName);
        switch (format) {
            case NCM: {
                NcmConverter.Result result = NcmConverter.convert(context, inputUri, outputTreeUri);
                return new Result(result.outputName, "NCM");
            }
            case QMC_MP3:
            case QMC_FLAC:
            case QMC_OGG:
                return convertQmc(context, inputUri, outputTreeUri, displayName, format);
            case KGM:
            case VPR:
                return convertKgm(context, inputUri, outputTreeUri, displayName, format);
            case KGG:
                throw new IOException(
                        "缺少解密密钥：请先用电脑版酷狗音乐客户端完整播放一次该文件，"
                                + "让密钥写入 KGMusicV3.db，再使用 Windows 版 music_decode.exe 解码");
            default:
                throw new IOException("不支持的加密音乐格式");
        }
    }

    static boolean isSupportedUri(Context context, Uri uri, String displayName) {
        try {
            return detectFormat(context, uri, displayName) != Format.UNSUPPORTED;
        } catch (Exception ignored) {
            return false;
        }
    }

    static boolean isCandidateFileName(String displayName) {
        if (displayName == null) {
            return false;
        }
        String lower = displayName.toLowerCase(Locale.US);
        return lower.endsWith(".ncm")
                || lower.endsWith(".qmc3")
                || lower.endsWith(".qmc0")
                || lower.endsWith(".qmcflac")
                || lower.endsWith(".qmcogg")
                || lower.endsWith(".kgm")
                || lower.endsWith(".kgma")
                || lower.endsWith(".vpr")
                || lower.endsWith(".kgg")
                || lower.endsWith(".flac");
    }

    private static Format detectFormat(Context context, Uri uri, String displayName) throws IOException {
        String lower = displayName == null ? "" : displayName.toLowerCase(Locale.US);
        if (lower.endsWith(".ncm")) {
            return Format.NCM;
        }
        if (lower.endsWith(".qmc3") || lower.endsWith(".qmc0")) {
            return Format.QMC_MP3;
        }
        if (lower.endsWith(".qmcflac")) {
            return Format.QMC_FLAC;
        }
        if (lower.endsWith(".qmcogg")) {
            return Format.QMC_OGG;
        }
        if (lower.endsWith(".kgg")) {
            return Format.KGG;
        }
        if (!(lower.endsWith(".kgm") || lower.endsWith(".kgma")
                || lower.endsWith(".vpr") || lower.endsWith(".flac"))) {
            return Format.UNSUPPORTED;
        }

        InputStream input = context.getContentResolver().openInputStream(uri);
        try {
            if (input == null) {
                return Format.UNSUPPORTED;
            }
            byte[] header = readBytes(input, 16);
            if (equalsBytes(header, VPR_HEADER)) {
                return Format.VPR;
            }
            if (equalsBytes(header, KGM_HEADER)) {
                return Format.KGM;
            }
            return Format.UNSUPPORTED;
        } finally {
            if (input != null) {
                input.close();
            }
        }
    }

    private static Result convertQmc(Context context, Uri inputUri, Uri outputTreeUri,
                                     String displayName, Format format) throws IOException {
        String extension = format == Format.QMC_FLAC ? "flac" : format == Format.QMC_OGG ? "ogg" : "mp3";
        String mimeType = extension.equals("flac") ? "audio/flac"
                : extension.equals("ogg") ? "audio/ogg" : "audio/mpeg";
        String outputName = replaceExtension(displayName, extension);
        Uri outputUri = createOutputDocument(context, outputTreeUri, mimeType, outputName);

        InputStream input = context.getContentResolver().openInputStream(inputUri);
        OutputStream output = context.getContentResolver().openOutputStream(outputUri);
        try {
            if (input == null || output == null) {
                throw new IOException("无法打开输入或输出文件");
            }

            QmcSeed seed = new QmcSeed();
            byte[] buffer = new byte[1024 * 1024];
            int read;
            while ((read = input.read(buffer)) != -1) {
                for (int i = 0; i < read; i++) {
                    buffer[i] = (byte) ((buffer[i] & 0xff) ^ seed.next());
                }
                output.write(buffer, 0, read);
            }
        } finally {
            if (input != null) {
                input.close();
            }
            if (output != null) {
                output.close();
            }
        }
        return new Result(outputName, "QMC");
    }

    private static Result convertKgm(Context context, Uri inputUri, Uri outputTreeUri,
                                     String displayName, Format format) throws Exception {
        MappedByteBuffer mask = getKgmMask(context);
        InputStream rawInput = context.getContentResolver().openInputStream(inputUri);
        if (rawInput == null) {
            throw new IOException("无法打开输入文件");
        }

        BufferedInputStream input = new BufferedInputStream(rawInput);
        byte[] header = readBytes(input, 44);
        int headerLength = readIntLe(header, 16);
        if (headerLength < 44) {
            throw new IOException("KGM 文件头长度无效");
        }
        byte[] predefinedKey = new byte[16];
        System.arraycopy(header, 28, predefinedKey, 0, predefinedKey.length);
        skipFully(input, headerLength - 44);

        byte[] buffer = new byte[1024 * 1024];
        int read = input.read(buffer);
        if (read <= 0) {
            throw new IOException("KGM 音频数据为空");
        }
        long offset = decryptKgmChunk(buffer, read, 0, predefinedKey, mask,
                format == Format.VPR ? VPR_KEY : KGM_KEY);

        String extension = detectAudioExtension(buffer, read);
        String mimeType = extension.equals("flac") ? "audio/flac"
                : extension.equals("ogg") ? "audio/ogg"
                : extension.equals("mp3") ? "audio/mpeg" : "application/octet-stream";
        String outputName = replaceExtension(displayName, extension);
        Uri outputUri = createOutputDocument(context, outputTreeUri, mimeType, outputName);
        OutputStream output = context.getContentResolver().openOutputStream(outputUri);
        try {
            if (output == null) {
                throw new IOException("无法创建输出文件");
            }
            output.write(buffer, 0, read);
            while ((read = input.read(buffer)) != -1) {
                offset = decryptKgmChunk(buffer, read, offset, predefinedKey, mask,
                        format == Format.VPR ? VPR_KEY : KGM_KEY);
                output.write(buffer, 0, read);
            }
        } finally {
            input.close();
            if (output != null) {
                output.close();
            }
        }
        return new Result(outputName, format == Format.VPR ? "VPR" : "KGM");
    }

    private static long decryptKgmChunk(byte[] buffer, int length, long offset,
                                        byte[] predefinedKey, MappedByteBuffer mask, byte[] formatKey) {
        for (int i = 0; i < length; i++, offset++) {
            int value = (predefinedKey[(int) (offset % predefinedKey.length)] & 0xff)
                    ^ (mask.get((int) (offset % KGM_MASK_SIZE)) & 0xff)
                    ^ (formatKey[(int) (offset % formatKey.length)] & 0xff);
            value ^= (value << 4) & 0xf0;
            buffer[i] = (byte) ((buffer[i] & 0xff) ^ value);
        }
        return offset;
    }

    private static MappedByteBuffer getKgmMask(Context context) throws IOException {
        if (cachedMask != null) {
            return cachedMask;
        }
        synchronized (MASK_LOCK) {
            if (cachedMask != null) {
                return cachedMask;
            }

            File maskFile = new File(context.getFilesDir(), "kgm-mask.bin");
            if (!maskFile.isFile() || maskFile.length() != KGM_MASK_SIZE) {
                unpackKgmMask(context, maskFile);
            }

            RandomAccessFile randomAccessFile = new RandomAccessFile(maskFile, "r");
            try {
                cachedMask = randomAccessFile.getChannel().map(
                        FileChannel.MapMode.READ_ONLY, 0, KGM_MASK_SIZE);
            } finally {
                randomAccessFile.close();
            }
            return cachedMask;
        }
    }

    private static void unpackKgmMask(Context context, File maskFile) throws IOException {
        File tempFile = new File(maskFile.getParentFile(), "kgm-mask.tmp");
        InputStream assetInput = context.getAssets().open("kgm.mask");
        XZInputStream xzInput = new XZInputStream(assetInput);
        FileOutputStream output = new FileOutputStream(tempFile);
        try {
            byte[] buffer = new byte[1024 * 1024];
            int read;
            while ((read = xzInput.read(buffer)) != -1) {
                output.write(buffer, 0, read);
            }
        } finally {
            output.close();
            xzInput.close();
            assetInput.close();
        }

        if (tempFile.length() != KGM_MASK_SIZE) {
            tempFile.delete();
            throw new IOException("KGM 掩码解压长度异常");
        }
        if (maskFile.exists() && !maskFile.delete()) {
            throw new IOException("无法替换旧 KGM 掩码缓存");
        }
        if (!tempFile.renameTo(maskFile)) {
            throw new IOException("无法保存 KGM 掩码缓存");
        }
    }

    private static Uri createOutputDocument(Context context, Uri treeUri, String mimeType, String displayName)
            throws IOException {
        Uri treeDocumentUri = DocumentsContract.buildDocumentUriUsingTree(
                treeUri, DocumentsContract.getTreeDocumentId(treeUri));
        Uri outputUri = DocumentsContract.createDocument(
                context.getContentResolver(), treeDocumentUri, mimeType, displayName);
        if (outputUri == null) {
            throw new IOException("创建输出文件失败");
        }
        return outputUri;
    }

    private static String replaceExtension(String displayName, String extension) {
        String name = displayName == null ? "output" : displayName;
        int dot = name.lastIndexOf('.');
        if (dot > 0) {
            name = name.substring(0, dot);
        }
        return name + "." + extension;
    }

    private static String detectAudioExtension(byte[] data, int length) {
        if (length >= 4 && data[0] == 'f' && data[1] == 'L' && data[2] == 'a' && data[3] == 'C') {
            return "flac";
        }
        if (length >= 4 && data[0] == 'O' && data[1] == 'g' && data[2] == 'g' && data[3] == 'S') {
            return "ogg";
        }
        if (length >= 3 && data[0] == 'I' && data[1] == 'D' && data[2] == '3') {
            return "mp3";
        }
        if (length >= 2 && (data[0] & 0xff) == 0xff && ((data[1] & 0xff) & 0xe0) == 0xe0) {
            return "mp3";
        }
        return "bin";
    }

    private static boolean equalsBytes(byte[] left, byte[] right) {
        if (left.length != right.length) {
            return false;
        }
        for (int i = 0; i < left.length; i++) {
            if (left[i] != right[i]) {
                return false;
            }
        }
        return true;
    }

    private static int readIntLe(byte[] data, int offset) {
        return (data[offset] & 0xff)
                | ((data[offset + 1] & 0xff) << 8)
                | ((data[offset + 2] & 0xff) << 16)
                | ((data[offset + 3] & 0xff) << 24);
    }

    private static byte[] readBytes(InputStream input, int length) throws IOException {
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

    private static final class QmcSeed {
        private final int[][] seedMap = {
                {0x4a, 0xd6, 0xca, 0x90, 0x67, 0xf7, 0x52},
                {0x5e, 0x95, 0x23, 0x9f, 0x13, 0x11, 0x7e},
                {0x47, 0x74, 0x3d, 0x90, 0xaa, 0x3f, 0x51},
                {0xc6, 0x09, 0xd5, 0x9f, 0xfa, 0x66, 0xf9},
                {0xf3, 0xd6, 0xa1, 0x90, 0xa0, 0xf7, 0xf0},
                {0x1d, 0x95, 0xde, 0x9f, 0x84, 0x11, 0xf4},
                {0x0e, 0x74, 0xbb, 0x90, 0xbc, 0x3f, 0x92},
                {0x00, 0x09, 0x5b, 0x9f, 0x62, 0x66, 0xa1}
        };
        private int x = -1;
        private int y = 8;
        private int dx = 1;
        private int index = -1;

        int next() {
            index++;
            int result;
            if (x < 0) {
                dx = 1;
                y = (8 - y) % 8;
                result = 0xc3;
            } else if (x > 6) {
                dx = -1;
                y = 7 - y;
                result = 0xd8;
            } else {
                result = seedMap[y][x];
            }
            x += dx;
            if (index == 0x8000 || (index > 0x8000 && (index + 1) % 0x8000 == 0)) {
                return next();
            }
            return result;
        }
    }
}
