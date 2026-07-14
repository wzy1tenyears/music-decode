#pragma once

#include <filesystem>
#include <string>

enum class ProtectedAudioFormat
{
    Ncm,
    QmcMp3,
    QmcFlac,
    QmcOgg,
    Kgm,
    Vpr,
    Kgg,
    Unsupported
};

struct DecodeResult
{
    bool success = false;
    std::filesystem::path outputPath;
    std::string error;
};

ProtectedAudioFormat detectProtectedAudioFormat(const std::filesystem::path &path);
bool isSupportedProtectedAudio(const std::filesystem::path &path);
const char *protectedAudioFormatName(ProtectedAudioFormat format);
DecodeResult decodeProtectedAudio(const std::filesystem::path &inputPath,
                                  const std::filesystem::path &outputDirectory);
