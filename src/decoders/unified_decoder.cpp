#include "unified_decoder.h"

#include <algorithm>
#include <array>
#include <cctype>
#include <cstdint>
#include <fstream>
#include <memory>
#include <mutex>
#include <sstream>
#include <vector>

#include "xz_config.h"

#if defined(_WIN32)
#include <windows.h>
#endif

namespace fs = std::filesystem;

namespace
{
constexpr int KGM_MASK_RESOURCE_ID = 101;
constexpr int KGG_HELPER_RESOURCE_ID = 102;
constexpr std::array<unsigned char, 16> KGM_HEADER = {
    0x7c, 0xd5, 0x32, 0xeb, 0x86, 0x02, 0x7f, 0x4b,
    0xa8, 0xaf, 0xa6, 0x8e, 0x0f, 0xf9, 0x91, 0xe4};
constexpr std::array<unsigned char, 16> VPR_HEADER = {
    0x05, 0x28, 0xbc, 0x96, 0xe9, 0xe4, 0x5a, 0x43,
    0x91, 0xaa, 0xbd, 0xd0, 0x7a, 0xf5, 0x36, 0x31};
constexpr std::array<unsigned char, 17> KGM_KEY = {
    0x2a, 0xd6, 0x01, 0x3b, 0x64, 0xf9, 0x9f, 0x01, 0x8c,
    0xa6, 0x49, 0xe5, 0xf0, 0x5d, 0x3f, 0xa7, 0x2b};
constexpr std::array<unsigned char, 17> VPR_KEY = {
    0x05, 0x28, 0xbc, 0x96, 0xe9, 0xe4, 0x5a, 0x43, 0x91,
    0xaa, 0xbd, 0xd0, 0x7a, 0xf5, 0x36, 0x31, 0x00};

std::string lowerExtension(const fs::path &path)
{
    auto extension = path.extension().u8string();
    std::transform(extension.begin(), extension.end(), extension.begin(), [](unsigned char value) {
        return static_cast<char>(std::tolower(value));
    });
    return extension;
}

bool startsWith(const std::array<unsigned char, 16> &actual,
                const std::array<unsigned char, 16> &expected)
{
    return std::equal(actual.begin(), actual.end(), expected.begin());
}

bool readHeader(const fs::path &path, std::array<unsigned char, 16> &header)
{
    std::ifstream input(path, std::ios::binary);
    if (!input)
    {
        return false;
    }
    input.read(reinterpret_cast<char *>(header.data()), static_cast<std::streamsize>(header.size()));
    return input.gcount() == static_cast<std::streamsize>(header.size());
}

class QmcSeed
{
public:
    unsigned char next()
    {
        ++index_;
        unsigned char result;
        if (x_ < 0)
        {
            dx_ = 1;
            y_ = (8 - y_) % 8;
            result = 0xc3;
        }
        else if (x_ > 6)
        {
            dx_ = -1;
            y_ = 7 - y_;
            result = 0xd8;
        }
        else
        {
            result = seedMap_[y_][x_];
        }

        x_ += dx_;
        if (index_ == 0x8000 || (index_ > 0x8000 && (index_ + 1) % 0x8000 == 0))
        {
            return next();
        }
        return result;
    }

private:
    int x_ = -1;
    int y_ = 8;
    int dx_ = 1;
    int index_ = -1;
    const std::array<std::array<unsigned char, 7>, 8> seedMap_ = {{
        {{0x4a, 0xd6, 0xca, 0x90, 0x67, 0xf7, 0x52}},
        {{0x5e, 0x95, 0x23, 0x9f, 0x13, 0x11, 0x7e}},
        {{0x47, 0x74, 0x3d, 0x90, 0xaa, 0x3f, 0x51}},
        {{0xc6, 0x09, 0xd5, 0x9f, 0xfa, 0x66, 0xf9}},
        {{0xf3, 0xd6, 0xa1, 0x90, 0xa0, 0xf7, 0xf0}},
        {{0x1d, 0x95, 0xde, 0x9f, 0x84, 0x11, 0xf4}},
        {{0x0e, 0x74, 0xbb, 0x90, 0xbc, 0x3f, 0x92}},
        {{0x00, 0x09, 0x5b, 0x9f, 0x62, 0x66, 0xa1}},
    }};
};

struct MaskView
{
    const unsigned char *data = nullptr;
    std::size_t size = 0;
    std::vector<unsigned char> owned;
};

MaskView loadKgmMask()
{
    MaskView compressed;
#if defined(_WIN32)
    HRSRC resource =
        FindResourceW(nullptr, MAKEINTRESOURCEW(KGM_MASK_RESOURCE_ID), MAKEINTRESOURCEW(10));
    if (resource != nullptr)
    {
        HGLOBAL loaded = LoadResource(nullptr, resource);
        if (loaded != nullptr)
        {
            compressed.data = static_cast<const unsigned char *>(LockResource(loaded));
            compressed.size = static_cast<std::size_t>(SizeofResource(nullptr, resource));
        }
    }
#endif

    if (compressed.data == nullptr)
    {
        std::ifstream input(fs::u8path("assets/kgm.mask"), std::ios::binary);
        if (!input)
        {
            return compressed;
        }
        input.seekg(0, std::ios::end);
        const auto length = input.tellg();
        input.seekg(0, std::ios::beg);
        if (length <= 0)
        {
            return compressed;
        }
        compressed.owned.resize(static_cast<std::size_t>(length));
        input.read(reinterpret_cast<char *>(compressed.owned.data()),
                   static_cast<std::streamsize>(compressed.owned.size()));
        compressed.data = compressed.owned.data();
        compressed.size = compressed.owned.size();
    }

    MaskView decompressed;
    constexpr std::size_t expectedMaskSize = 81979061;
    decompressed.owned.resize(expectedMaskSize);

    xz_crc32_init();
    xz_crc64_init();
    xz_dec *decoder = xz_dec_init(XZ_SINGLE, 0);
    if (decoder == nullptr)
    {
        return MaskView{};
    }

    xz_buf buffer{};
    buffer.in = compressed.data;
    buffer.in_pos = 0;
    buffer.in_size = compressed.size;
    buffer.out = decompressed.owned.data();
    buffer.out_pos = 0;
    buffer.out_size = decompressed.owned.size();
    const auto status = xz_dec_run(decoder, &buffer);
    xz_dec_end(decoder);

    if (status != XZ_STREAM_END || buffer.out_pos != expectedMaskSize)
    {
        return MaskView{};
    }

    decompressed.data = decompressed.owned.data();
    decompressed.size = decompressed.owned.size();
    return decompressed;
}

const MaskView &kgmMask()
{
    static const MaskView mask = loadKgmMask();
    return mask;
}

#if defined(_WIN32)
std::wstring quoteWindowsArgument(const std::wstring &argument)
{
    if (argument.empty())
    {
        return L"\"\"";
    }
    if (argument.find_first_of(L" \t\n\v\"") == std::wstring::npos)
    {
        return argument;
    }

    std::wstring result = L"\"";
    std::size_t slashes = 0;
    for (wchar_t value : argument)
    {
        if (value == L'\\')
        {
            ++slashes;
            continue;
        }
        if (value == L'"')
        {
            result.append(slashes * 2 + 1, L'\\');
            result.push_back(value);
            slashes = 0;
            continue;
        }
        result.append(slashes, L'\\');
        slashes = 0;
        result.push_back(value);
    }
    result.append(slashes * 2, L'\\');
    result.push_back(L'"');
    return result;
}

bool extractResourceToFile(int resourceId, const fs::path &destination)
{
    HRSRC resource =
        FindResourceW(nullptr, MAKEINTRESOURCEW(resourceId), MAKEINTRESOURCEW(10));
    if (resource == nullptr)
    {
        return false;
    }
    HGLOBAL loaded = LoadResource(nullptr, resource);
    if (loaded == nullptr)
    {
        return false;
    }
    const auto *data = static_cast<const unsigned char *>(LockResource(loaded));
    const auto size = static_cast<std::uintmax_t>(SizeofResource(nullptr, resource));
    if (data == nullptr || size == 0)
    {
        return false;
    }

    std::error_code error;
    if (fs::exists(destination, error) && fs::file_size(destination, error) == size)
    {
        return true;
    }
    fs::create_directories(destination.parent_path(), error);
    std::ofstream output(destination, std::ios::binary | std::ios::trunc);
    if (!output)
    {
        return false;
    }
    output.write(reinterpret_cast<const char *>(data), static_cast<std::streamsize>(size));
    return output.good();
}

fs::path kggHelperPath()
{
    wchar_t localAppData[MAX_PATH] = {};
    const auto length = GetEnvironmentVariableW(
        L"LOCALAPPDATA", localAppData, static_cast<DWORD>(std::size(localAppData)));
    fs::path root;
    if (length > 0 && length < std::size(localAppData))
    {
        root = fs::path(localAppData);
    }
    else
    {
        root = fs::temp_directory_path();
    }
    const auto helper = root / L"music_decode" / L"kgg-helper.exe";
    return extractResourceToFile(KGG_HELPER_RESOURCE_ID, helper) ? helper : fs::path();
}

DecodeResult decodeKgg(const fs::path &inputPath, const fs::path &outputDirectory)
{
    DecodeResult result;
    const auto helper = kggHelperPath();
    if (helper.empty())
    {
        result.error = "无法解包 KGG 解码核心";
        return result;
    }

    const auto targetDirectory =
        outputDirectory.empty() ? inputPath.parent_path() : outputDirectory;
    std::error_code error;
    fs::create_directories(targetDirectory, error);

    SECURITY_ATTRIBUTES security{};
    security.nLength = sizeof(security);
    security.bInheritHandle = TRUE;
    HANDLE readPipe = nullptr;
    HANDLE writePipe = nullptr;
    if (!CreatePipe(&readPipe, &writePipe, &security, 0))
    {
        result.error = "无法创建 KGG 助手输出管道";
        return result;
    }
    SetHandleInformation(readPipe, HANDLE_FLAG_INHERIT, 0);

    std::wstring command = quoteWindowsArgument(helper.wstring()) + L" " +
                           quoteWindowsArgument(inputPath.wstring()) + L" " +
                           quoteWindowsArgument(targetDirectory.wstring());
    std::vector<wchar_t> mutableCommand(command.begin(), command.end());
    mutableCommand.push_back(L'\0');

    STARTUPINFOW startup{};
    startup.cb = sizeof(startup);
    startup.dwFlags = STARTF_USESTDHANDLES;
    startup.hStdOutput = writePipe;
    startup.hStdError = writePipe;
    startup.hStdInput = GetStdHandle(STD_INPUT_HANDLE);
    PROCESS_INFORMATION process{};

    const BOOL started = CreateProcessW(
        helper.wstring().c_str(), mutableCommand.data(), nullptr, nullptr, TRUE,
        CREATE_NO_WINDOW, nullptr, nullptr, &startup, &process);
    CloseHandle(writePipe);
    if (!started)
    {
        CloseHandle(readPipe);
        result.error = "无法启动 KGG 解码核心";
        return result;
    }

    std::string helperOutput;
    std::array<char, 4096> buffer{};
    DWORD read = 0;
    while (ReadFile(readPipe, buffer.data(), static_cast<DWORD>(buffer.size()), &read, nullptr) && read > 0)
    {
        helperOutput.append(buffer.data(), read);
    }
    CloseHandle(readPipe);
    WaitForSingleObject(process.hProcess, INFINITE);
    DWORD exitCode = 1;
    GetExitCodeProcess(process.hProcess, &exitCode);
    CloseHandle(process.hThread);
    CloseHandle(process.hProcess);

    if (exitCode != 0)
    {
        while (!helperOutput.empty() &&
               (helperOutput.back() == '\r' || helperOutput.back() == '\n'))
        {
            helperOutput.pop_back();
        }
        result.error = helperOutput.empty()
                           ? "缺少解密密钥：请先用酷狗音乐客户端播放一次该文件，再重新解码。"
                           : helperOutput;
        return result;
    }

    const auto marker = helperOutput.find("OUTPUT=");
    if (marker == std::string::npos)
    {
        result.error = "KGG 助手未返回输出路径";
        return result;
    }
    auto outputLine = helperOutput.substr(marker + 7);
    const auto lineEnd = outputLine.find_first_of("\r\n");
    if (lineEnd != std::string::npos)
    {
        outputLine.resize(lineEnd);
    }
    result.outputPath = fs::u8path(outputLine);
    result.success = fs::exists(result.outputPath);
    if (!result.success)
    {
        result.error = "KGG 助手未生成输出文件";
    }
    return result;
}
#endif

std::uint32_t readUint32Le(const unsigned char *value)
{
    return static_cast<std::uint32_t>(value[0]) |
           (static_cast<std::uint32_t>(value[1]) << 8) |
           (static_cast<std::uint32_t>(value[2]) << 16) |
           (static_cast<std::uint32_t>(value[3]) << 24);
}

std::string detectAudioExtension(const unsigned char *data, std::size_t size)
{
    if (size >= 4 && data[0] == 'f' && data[1] == 'L' && data[2] == 'a' && data[3] == 'C')
    {
        return ".flac";
    }
    if (size >= 4 && data[0] == 'O' && data[1] == 'g' && data[2] == 'g' && data[3] == 'S')
    {
        return ".ogg";
    }
    if (size >= 3 && data[0] == 'I' && data[1] == 'D' && data[2] == '3')
    {
        return ".mp3";
    }
    if (size >= 2 && data[0] == 0xff && (data[1] & 0xe0) == 0xe0)
    {
        return ".mp3";
    }
    return ".bin";
}

fs::path initialOutputPath(const fs::path &inputPath, const fs::path &outputDirectory)
{
    if (outputDirectory.empty())
    {
        return inputPath;
    }
    return outputDirectory / inputPath.filename();
}

DecodeResult decodeQmc(const fs::path &inputPath, const fs::path &outputDirectory,
                       ProtectedAudioFormat format)
{
    DecodeResult result;
    std::ifstream input(inputPath, std::ios::binary);
    if (!input)
    {
        result.error = "无法打开输入文件";
        return result;
    }

    fs::path outputPath = initialOutputPath(inputPath, outputDirectory);
    switch (format)
    {
    case ProtectedAudioFormat::QmcMp3:
        outputPath.replace_extension(".mp3");
        break;
    case ProtectedAudioFormat::QmcFlac:
        outputPath.replace_extension(".flac");
        break;
    case ProtectedAudioFormat::QmcOgg:
        outputPath.replace_extension(".ogg");
        break;
    default:
        result.error = "QMC 格式无效";
        return result;
    }

    fs::create_directories(outputPath.parent_path());
    std::ofstream output(outputPath, std::ios::binary);
    if (!output)
    {
        result.error = "无法创建输出文件";
        return result;
    }

    QmcSeed seed;
    std::vector<unsigned char> buffer(1 << 20);
    while (input)
    {
        input.read(reinterpret_cast<char *>(buffer.data()), static_cast<std::streamsize>(buffer.size()));
        const auto count = input.gcount();
        for (std::streamsize i = 0; i < count; ++i)
        {
            buffer[static_cast<std::size_t>(i)] ^= seed.next();
        }
        output.write(reinterpret_cast<const char *>(buffer.data()), count);
    }

    result.success = output.good();
    result.outputPath = outputPath;
    if (!result.success)
    {
        result.error = "写入输出文件失败";
    }
    return result;
}

DecodeResult decodeKgm(const fs::path &inputPath, const fs::path &outputDirectory,
                       ProtectedAudioFormat format)
{
    DecodeResult result;
    const auto &mask = kgmMask();
    if (mask.data == nullptr || mask.size == 0)
    {
        result.error = "KGM 掩码资源不可用";
        return result;
    }

    std::ifstream input(inputPath, std::ios::binary);
    if (!input)
    {
        result.error = "无法打开输入文件";
        return result;
    }

    std::array<unsigned char, 44> header{};
    input.read(reinterpret_cast<char *>(header.data()), static_cast<std::streamsize>(header.size()));
    if (input.gcount() != static_cast<std::streamsize>(header.size()))
    {
        result.error = "KGM 文件头不完整";
        return result;
    }

    const auto headerLength = readUint32Le(header.data() + 16);
    if (headerLength < header.size())
    {
        result.error = "KGM 文件头长度无效";
        return result;
    }

    std::array<unsigned char, 16> predefinedKey{};
    std::copy_n(header.begin() + 28, predefinedKey.size(), predefinedKey.begin());
    input.seekg(static_cast<std::streamoff>(headerLength), std::ios::beg);
    if (!input)
    {
        result.error = "无法定位 KGM 音频数据";
        return result;
    }

    const auto &formatKey = format == ProtectedAudioFormat::Vpr ? VPR_KEY : KGM_KEY;
    std::vector<unsigned char> buffer(1 << 20);
    std::uint64_t offset = 0;
    input.read(reinterpret_cast<char *>(buffer.data()), static_cast<std::streamsize>(buffer.size()));
    auto count = input.gcount();
    if (count <= 0)
    {
        result.error = "KGM 音频数据为空";
        return result;
    }

    auto decryptChunk = [&](std::streamsize length) {
        for (std::streamsize i = 0; i < length; ++i, ++offset)
        {
            unsigned char value = predefinedKey[static_cast<std::size_t>(offset % predefinedKey.size())] ^
                                  mask.data[static_cast<std::size_t>(offset % mask.size)] ^
                                  formatKey[static_cast<std::size_t>(offset % formatKey.size())];
            value ^= static_cast<unsigned char>((value << 4) & 0xf0);
            buffer[static_cast<std::size_t>(i)] ^= value;
        }
    };
    decryptChunk(count);

    fs::path outputPath = initialOutputPath(inputPath, outputDirectory);
    outputPath.replace_extension(detectAudioExtension(buffer.data(), static_cast<std::size_t>(count)));
    fs::create_directories(outputPath.parent_path());
    std::ofstream output(outputPath, std::ios::binary);
    if (!output)
    {
        result.error = "无法创建输出文件";
        return result;
    }
    output.write(reinterpret_cast<const char *>(buffer.data()), count);

    while (input)
    {
        input.read(reinterpret_cast<char *>(buffer.data()), static_cast<std::streamsize>(buffer.size()));
        count = input.gcount();
        if (count <= 0)
        {
            break;
        }
        decryptChunk(count);
        output.write(reinterpret_cast<const char *>(buffer.data()), count);
    }

    result.success = output.good();
    result.outputPath = outputPath;
    if (!result.success)
    {
        result.error = "写入输出文件失败";
    }
    return result;
}
} // namespace

ProtectedAudioFormat detectProtectedAudioFormat(const fs::path &path)
{
    const auto extension = lowerExtension(path);
    if (extension == ".ncm")
    {
        return ProtectedAudioFormat::Ncm;
    }
    if (extension == ".qmc3" || extension == ".qmc0")
    {
        return ProtectedAudioFormat::QmcMp3;
    }
    if (extension == ".qmcflac")
    {
        return ProtectedAudioFormat::QmcFlac;
    }
    if (extension == ".qmcogg")
    {
        return ProtectedAudioFormat::QmcOgg;
    }
    if (extension == ".kgg")
    {
        return ProtectedAudioFormat::Kgg;
    }

    if (extension == ".kgm" || extension == ".kgma" || extension == ".vpr" || extension == ".flac")
    {
        std::array<unsigned char, 16> header{};
        if (readHeader(path, header))
        {
            if (startsWith(header, VPR_HEADER))
            {
                return ProtectedAudioFormat::Vpr;
            }
            if (startsWith(header, KGM_HEADER))
            {
                return ProtectedAudioFormat::Kgm;
            }
        }
    }
    return ProtectedAudioFormat::Unsupported;
}

bool isSupportedProtectedAudio(const fs::path &path)
{
    return detectProtectedAudioFormat(path) != ProtectedAudioFormat::Unsupported;
}

const char *protectedAudioFormatName(ProtectedAudioFormat format)
{
    switch (format)
    {
    case ProtectedAudioFormat::Ncm:
        return "NCM";
    case ProtectedAudioFormat::QmcMp3:
    case ProtectedAudioFormat::QmcFlac:
    case ProtectedAudioFormat::QmcOgg:
        return "QMC";
    case ProtectedAudioFormat::Kgm:
        return "KGM";
    case ProtectedAudioFormat::Vpr:
        return "VPR";
    case ProtectedAudioFormat::Kgg:
        return "KGG";
    default:
        return "未知";
    }
}

DecodeResult decodeProtectedAudio(const fs::path &inputPath, const fs::path &outputDirectory)
{
    const auto format = detectProtectedAudioFormat(inputPath);
    switch (format)
    {
    case ProtectedAudioFormat::QmcMp3:
    case ProtectedAudioFormat::QmcFlac:
    case ProtectedAudioFormat::QmcOgg:
        return decodeQmc(inputPath, outputDirectory, format);
    case ProtectedAudioFormat::Kgm:
    case ProtectedAudioFormat::Vpr:
        return decodeKgm(inputPath, outputDirectory, format);
    case ProtectedAudioFormat::Kgg:
    {
#if defined(_WIN32)
        return decodeKgg(inputPath, outputDirectory);
#else
        DecodeResult result;
        result.error = "KGG 解码目前仅支持 Windows 酷狗客户端密钥缓存";
        return result;
#endif
    }
    default:
    {
        DecodeResult result;
        result.error = "不支持的加密格式";
        return result;
    }
    }
}
