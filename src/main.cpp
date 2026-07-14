#include "ncmcrypt.h"

#include <algorithm>
#include <atomic>
#include <cctype>
#include <filesystem>
#include <iostream>
#include <mutex>
#include <stdexcept>
#include <string>
#include <sstream>
#include <thread>
#include <vector>

#if defined(_WIN32)
#include "platform.h"
#endif

#include "color.h"
#include "cxxopts.hpp"
#include "unified_decoder.h"

namespace fs = std::filesystem;

namespace
{
struct CliStats
{
    int converted = 0;
    int skipped = 0;
    int failed = 0;
};

bool gInputClosed = false;
std::mutex gConsoleMutex;

struct WorkItem
{
    fs::path filePath;
    fs::path outputDir;
};

std::string toLower(std::string value)
{
    std::transform(value.begin(), value.end(), value.begin(), [](unsigned char ch) {
        return static_cast<char>(std::tolower(ch));
    });
    return value;
}

unsigned int defaultThreadCount()
{
    const auto hardwareThreads = std::thread::hardware_concurrency();
    return hardwareThreads == 0 ? 4 : hardwareThreads;
}

unsigned int normalizeThreadCount(unsigned int requested)
{
    if (requested == 0)
    {
        return defaultThreadCount();
    }

    return std::max(1u, requested);
}

void writeInfo(const std::string &message)
{
    std::lock_guard<std::mutex> lock(gConsoleMutex);
    std::cout << message << std::endl;
}

void writeError(const std::string &message)
{
    std::lock_guard<std::mutex> lock(gConsoleMutex);
    std::cerr << message << std::endl;
}

bool ensureOutputDirectory(const fs::path &outputDir)
{
    if (outputDir.empty())
    {
        return true;
    }

    if (fs::exists(outputDir) && !fs::is_directory(outputDir))
    {
        writeError(std::string(BOLDRED) + "[错误] " + RESET + "'" + outputDir.u8string() + "' 不是有效目录。");
        return false;
    }

    std::error_code error;
    fs::create_directories(outputDir, error);
    if (error)
    {
        writeError(std::string(BOLDRED) + "[错误] " + RESET + "创建输出目录失败 '" + outputDir.u8string() +
                   "'：" + error.message());
        return false;
    }

    return true;
}

bool processFile(const fs::path &filePath, const fs::path &outputDir, bool removeSource)
{
    if (!fs::exists(filePath))
    {
        writeError(std::string(BOLDRED) + "[错误] " + RESET + "文件 '" + filePath.u8string() + "' 不存在。");
        return false;
    }

    if (!fs::is_regular_file(filePath))
    {
        writeError(std::string(BOLDRED) + "[错误] " + RESET + "'" + filePath.u8string() + "' 不是普通文件。");
        return false;
    }

    const auto format = detectProtectedAudioFormat(filePath);
    if (format == ProtectedAudioFormat::Unsupported)
    {
        return false;
    }

    try
    {
        fs::path decodedPath;
        if (format == ProtectedAudioFormat::Ncm)
        {
            NeteaseCrypt crypt(filePath.u8string());
            crypt.Dump(outputDir.u8string());
            crypt.FixMetadata();
            decodedPath = crypt.dumpFilepath();
        }
        else
        {
            const auto result = decodeProtectedAudio(filePath, outputDir);
            if (!result.success)
            {
                writeError(std::string("[失败] [") + protectedAudioFormatName(format) + "] '" +
                           filePath.u8string() + "'：" + result.error);
                return false;
            }
            decodedPath = result.outputPath;
        }

        std::stringstream message;
        message << BOLDGREEN << "[完成] " << RESET << "[" << protectedAudioFormatName(format) << "] '"
                << filePath.u8string() << "' -> '" << decodedPath.u8string() << "'";

        if (removeSource)
        {
            fs::remove(filePath);
            message << "，已删除源文件";
        }

        writeInfo(message.str());
        return true;
    }
    catch (const std::invalid_argument &error)
    {
        writeError(std::string(BOLDRED) + "[异常] " + RESET + RED + error.what() + RESET + " '" +
                   filePath.u8string() + "'");
    }
    catch (const std::exception &error)
    {
        writeError(std::string(BOLDRED) + "[错误] " + RESET + error.what() + " '" + filePath.u8string() + "'");
    }
    catch (...)
    {
        writeError(std::string(BOLDRED) + "[错误] " + RESET + "处理文件时发生未知异常 '" + filePath.u8string() +
                   "'。");
    }

    return false;
}

void printSummary(const CliStats &stats)
{
    std::cout << BOLDBLUE << "[汇总] " << RESET << "成功：" << stats.converted
              << "，跳过：" << stats.skipped << "，失败：" << stats.failed << std::endl;
}

void printThreadCount(unsigned int threads)
{
    std::cout << "[线程] 使用 " << threads << " 个线程。" << std::endl;
}

std::string trim(std::string value)
{
    const auto first = value.find_first_not_of(" \t\r\n\"");
    if (first == std::string::npos)
    {
        return "";
    }

    const auto last = value.find_last_not_of(" \t\r\n\"");
    return value.substr(first, last - first + 1);
}

std::string promptLine(const std::string &message)
{
    std::string value;
    std::cout << message;
    if (!std::getline(std::cin, value))
    {
        gInputClosed = true;
        return "";
    }
    return trim(value);
}

bool promptYesNo(const std::string &message, bool defaultValue = false)
{
    const auto suffix = defaultValue ? " [Y/n]: " : " [y/N]: ";
    const auto answer = toLower(promptLine(message + suffix));

    if (answer.empty())
    {
        return defaultValue;
    }

    return answer == "y" || answer == "yes" || answer == "1" || answer == "true";
}

std::vector<std::string> splitFileList(const std::string &line)
{
    std::vector<std::string> files;
    std::stringstream stream(line);
    std::string item;

    while (std::getline(stream, item, ';'))
    {
        item = trim(item);
        if (!item.empty())
        {
            files.push_back(item);
        }
    }

    return files;
}

void processPath(const fs::path &filePath, const fs::path &outputDir, bool removeSource, CliStats &stats)
{
    if (!isSupportedProtectedAudio(filePath))
    {
        ++stats.skipped;
        return;
    }

    if (processFile(filePath, outputDir, removeSource))
    {
        ++stats.converted;
    }
    else
    {
        ++stats.failed;
    }
}

CliStats processWorkItems(const std::vector<WorkItem> &items, bool removeSource, unsigned int threadCount)
{
    CliStats stats;
    if (items.empty())
    {
        return stats;
    }

    const auto workersToStart = std::min<unsigned int>(normalizeThreadCount(threadCount),
                                                       static_cast<unsigned int>(items.size()));
    std::atomic_size_t nextIndex{0};
    std::atomic_int converted{0};
    std::atomic_int skipped{0};
    std::atomic_int failed{0};
    std::vector<std::thread> workers;

    printThreadCount(workersToStart);

    for (unsigned int i = 0; i < workersToStart; ++i)
    {
        workers.emplace_back([&]() {
            for (;;)
            {
                const auto index = nextIndex.fetch_add(1);
                if (index >= items.size())
                {
                    break;
                }

                const auto &item = items[index];
                if (!isSupportedProtectedAudio(item.filePath))
                {
                    ++skipped;
                    continue;
                }

                if (processFile(item.filePath, item.outputDir, removeSource))
                {
                    ++converted;
                }
                else
                {
                    ++failed;
                }
            }
        });
    }

    for (auto &worker : workers)
    {
        worker.join();
    }

    stats.converted = converted.load();
    stats.skipped = skipped.load();
    stats.failed = failed.load();
    return stats;
}

int processDirectory(const fs::path &sourceDir, const fs::path &outputDir, bool hasOutputDir, bool recursive,
                     bool removeSource, unsigned int threadCount)
{
    if (!fs::is_directory(sourceDir))
    {
        std::cerr << BOLDRED << "[错误] " << RESET << "'" << sourceDir.u8string()
                  << "' 不是有效目录。" << std::endl;
        return 1;
    }

    std::vector<WorkItem> items;
    CliStats stats;

    if (recursive)
    {
        for (const auto &entry : fs::recursive_directory_iterator(sourceDir))
        {
            if (!entry.is_regular_file())
            {
                continue;
            }

            const auto filePath = fs::u8path(entry.path().u8string());
            auto targetDir = fs::u8path("");

            if (hasOutputDir)
            {
                targetDir = outputDir / fs::relative(filePath.parent_path(), sourceDir);
                if (!ensureOutputDirectory(targetDir))
                {
                    ++stats.failed;
                    continue;
                }
            }

            items.push_back({filePath, targetDir});
        }
    }
    else
    {
        for (const auto &entry : fs::directory_iterator(sourceDir))
        {
            if (entry.is_regular_file())
            {
                items.push_back({fs::u8path(entry.path().u8string()), hasOutputDir ? outputDir : fs::u8path("")});
            }
        }
    }

    stats = processWorkItems(items, removeSource, threadCount);
    printSummary(stats);

    if (stats.converted == 0 && stats.failed == 0)
    {
        std::cerr << BOLDYELLOW << "[提示] " << RESET
                  << "没有找到支持的加密音乐文件（NCM/QMC/KGM/VPR/KGG）。" << std::endl;
        return 1;
    }

    return stats.failed == 0 ? 0 : 1;
}

int processFiles(const std::vector<std::string> &filePaths, const fs::path &outputDir, bool hasOutputDir,
                 bool removeSource, unsigned int threadCount)
{
    std::vector<WorkItem> items;

    for (const auto &filePath : filePaths)
    {
        items.push_back({fs::u8path(filePath), hasOutputDir ? outputDir : fs::u8path("")});
    }

    const auto stats = processWorkItems(items, removeSource, threadCount);
    printSummary(stats);
    if (stats.converted == 0 && stats.failed == 0)
    {
        std::cerr << BOLDYELLOW << "[提示] " << RESET
                  << "没有找到支持的加密音乐文件（NCM/QMC/KGM/VPR/KGG）。" << std::endl;
    }

    return stats.failed == 0 && stats.converted > 0 ? 0 : 1;
}

unsigned int promptThreadCount()
{
    const auto defaultThreads = defaultThreadCount();
    const auto line = promptLine("线程数（留空自动，默认 " + std::to_string(defaultThreads) + "）：");
    if (gInputClosed || line.empty())
    {
        return defaultThreads;
    }

    try
    {
        return normalizeThreadCount(static_cast<unsigned int>(std::stoul(line)));
    }
    catch (...)
    {
        std::cerr << "[提示] 线程数无效，已使用默认值 " << defaultThreads << "。" << std::endl;
        return defaultThreads;
    }
}

void waitForEnter()
{
    std::cout << std::endl << "按回车继续...";
    std::string ignored;
    std::getline(std::cin, ignored);
}

int runInteractiveCli()
{
    for (;;)
    {
        std::cout << std::endl;
        std::cout << "music_decode" << std::endl;
        std::cout << "1) 一键扫描文件夹并解码" << std::endl;
        std::cout << "2) 解码一个或多个文件" << std::endl;
        std::cout << "0) 退出" << std::endl;

        const auto choice = promptLine("请选择：");
        if (gInputClosed)
        {
            return 0;
        }

        if (choice == "0" || toLower(choice) == "q" || toLower(choice) == "quit")
        {
            return 0;
        }

        if (choice.empty())
        {
            continue;
        }

        if (choice == "2")
        {
            const auto line = promptLine(
                "请输入加密音乐文件路径，多个文件用英文分号（;）分隔：");
            if (gInputClosed)
            {
                return 0;
            }

            auto files = splitFileList(line);
            if (files.empty())
            {
                std::cerr << BOLDYELLOW << "[提示] " << RESET << "未输入文件。" << std::endl;
                waitForEnter();
                continue;
            }

            const auto output = promptLine("输出目录（留空则输出到源文件所在目录）：");
            if (gInputClosed)
            {
                return 0;
            }

            const bool hasOutputDir = !output.empty();
            const auto outputDir = hasOutputDir ? fs::u8path(output) : fs::u8path("");

            if (hasOutputDir && !ensureOutputDirectory(outputDir))
            {
                waitForEnter();
                continue;
            }

            const auto threadCount = promptThreadCount();
            if (gInputClosed)
            {
                return 0;
            }

            const bool removeSource = promptYesNo("解码成功后是否删除源文件？");
            processFiles(files, outputDir, hasOutputDir, removeSource, threadCount);
            waitForEnter();
            continue;
        }

        if (choice == "1")
        {
            const auto source = promptLine("请输入需要自动扫描的文件夹：");
            if (gInputClosed)
            {
                return 0;
            }

            if (source.empty())
            {
                std::cerr << BOLDYELLOW << "[提示] " << RESET << "未输入目录。" << std::endl;
                waitForEnter();
                continue;
            }

            const bool recursive = true;

            const auto output = promptLine("输出目录（留空则输出到源目录）：");
            if (gInputClosed)
            {
                return 0;
            }

            const bool hasOutputDir = !output.empty();
            const auto outputDir = hasOutputDir ? fs::u8path(output) : fs::u8path("");

            if (hasOutputDir && !ensureOutputDirectory(outputDir))
            {
                waitForEnter();
                continue;
            }

            const auto threadCount = promptThreadCount();
            if (gInputClosed)
            {
                return 0;
            }

            const bool removeSource = promptYesNo("解码成功后是否删除源文件？");
            processDirectory(fs::u8path(source), outputDir, hasOutputDir, recursive, removeSource, threadCount);
            waitForEnter();
            continue;
        }

        std::cerr << BOLDYELLOW << "[提示] " << RESET << "未知选项。" << std::endl;
        waitForEnter();
    }
}
} // namespace

int main(int argc, char **argv)
{
#if defined(_WIN32)
    win32_utf8argv(&argc, &argv);
#endif

    cxxopts::Options options(
        "music_decode",
        "自动识别并解码 NCM、QMC3/QMC0/QMCFLAC/QMCOGG、KGM/KGMA/VPR 和加密 FLAC。");

    options.add_options()
        ("h,help", "显示帮助")
        ("d,directory", "自动扫描指定目录内的支持格式", cxxopts::value<std::string>())
        ("r,recursive", "递归处理子目录")
        ("o,output", "输出目录", cxxopts::value<std::string>())
        ("m,remove", "解码成功后删除源文件")
        ("t,threads", "并发线程数，0 表示自动", cxxopts::value<unsigned int>()->default_value("0"))
        ("filenames", "输入加密音乐文件", cxxopts::value<std::vector<std::string>>());

    options.positional_help("<files>");
    options.parse_positional({"filenames"});

    if (argc <= 1)
    {
        return runInteractiveCli();
    }

    cxxopts::ParseResult result;
    try
    {
        result = options.parse(argc, argv);
    }
    catch (const cxxopts::exceptions::parsing &error)
    {
        std::cerr << BOLDRED << "[错误] " << RESET << error.what() << std::endl;
        std::cout << options.help() << std::endl;
        return 1;
    }

    if (result.count("help"))
    {
        std::cout << options.help() << std::endl;
        return 0;
    }

    const bool hasDirectory = result.count("directory") > 0;
    const bool hasFiles = result.count("filenames") > 0;
    const bool recursive = result["recursive"].as<bool>();
    const bool removeSource = result["remove"].as<bool>();
    const bool hasOutputDir = result.count("output") > 0;
    const unsigned int threadCount = normalizeThreadCount(result["threads"].as<unsigned int>());

    if (!hasDirectory && !hasFiles)
    {
        std::cout << options.help() << std::endl;
        return 1;
    }

    if (hasDirectory && hasFiles)
    {
        std::cerr << BOLDRED << "[错误] " << RESET
                  << "请在文件路径和 -d/--directory 目录模式之间二选一，不要同时使用。" << std::endl;
        return 1;
    }

    if (recursive && !hasDirectory)
    {
        std::cerr << BOLDRED << "[错误] " << RESET << "-r/--recursive 必须配合 -d/--directory 使用。" << std::endl;
        return 1;
    }

    fs::path outputDir = fs::u8path("");
    if (hasOutputDir)
    {
        outputDir = fs::u8path(result["output"].as<std::string>());
        if (!ensureOutputDirectory(outputDir))
        {
            return 1;
        }
    }

    if (hasDirectory)
    {
        return processDirectory(fs::u8path(result["directory"].as<std::string>()), outputDir, hasOutputDir,
                                recursive, removeSource, threadCount);
    }

    return processFiles(result["filenames"].as<std::vector<std::string>>(), outputDir, hasOutputDir, removeSource,
                        threadCount);
}
