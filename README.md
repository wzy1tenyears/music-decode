# music_decode

`music_decode` 是一个本地批量音乐解码工具，提供 Windows 可交互 CLI 和 Android APK。打开 Windows 版 `music_decode.exe` 不带参数运行时，会进入中文交互菜单；也可以用命令行参数批量处理。

本项目只用于处理你自己有权访问的本地音乐缓存文件。

## 功能

- 自动扫描文件夹并识别可解码格式
- 支持单文件、多文件和递归目录批量解码
- 支持多线程并发处理
- 支持选择输出目录
- 可选择解码成功后删除源文件
- 尽量保留原有音频元数据；NCM 会写入标题、歌手、专辑和封面
- KGM 掩码资源仅在遇到 KGM/KGMA/VPR/加密 FLAC 时才按需加载
- Windows 版 KGG 解码核心仅在遇到 `.kgg` 文件时才解包到本机缓存

## 支持格式

Windows EXE：

- `.ncm`
- `.qmc3`
- `.qmc0`
- `.qmcflac`
- `.qmcogg`
- `.kgm`
- `.kgma`
- `.vpr`
- 加密伪装 `.flac`
- `.kgg`

Android APK：

- `.ncm`
- `.qmc3`
- `.qmc0`
- `.qmcflac`
- `.qmcogg`
- `.kgm`
- `.kgma`
- `.vpr`
- 加密伪装 `.flac`

Android 版会识别 `.kgg` 并提示原因，但不会直接解码 KGG。

## KGG 注意事项

`.kgg` 依赖酷狗音乐客户端本机密钥缓存。遇到“缺少解密密钥”时，请先用 Windows 酷狗音乐客户端播放一次该文件，让客户端生成密钥缓存，然后重新用 `music_decode.exe` 解码。

KGG 解码目前仅支持 Windows 版。

## 直接使用

Windows：

```powershell
.\build-release-cli-mt\music_decode.exe
```

Android：

```powershell
adb install -r .\android-app\build\music_decode-release.apk
```

## Windows 命令行用法

显示帮助：

```powershell
.\music_decode.exe --help
```

解码一个或多个文件：

```powershell
.\music_decode.exe "D:\Music\a.ncm" "D:\Music\b.qmcflac"
```

扫描目录：

```powershell
.\music_decode.exe -d "D:\Music"
```

递归扫描目录：

```powershell
.\music_decode.exe -d "D:\Music" -r
```

指定输出目录：

```powershell
.\music_decode.exe -d "D:\Music" -r -o "D:\Output"
```

指定线程数：

```powershell
.\music_decode.exe -d "D:\Music" -r -t 8
```

解码成功后删除源文件：

```powershell
.\music_decode.exe -d "D:\Music" -r -m
```

参数说明：

- `-d, --directory`：扫描指定目录
- `-r, --recursive`：递归扫描子目录，必须配合 `-d`
- `-o, --output`：指定输出目录
- `-m, --remove`：解码成功后删除源文件
- `-t, --threads`：并发线程数，`0` 表示自动
- `-h, --help`：显示帮助

## Android 构建

Android 版是纯 Java 实现，不依赖 Android Studio、Gradle Android 插件或 NDK。需要本机已有 Android SDK、JDK，并安装 Android 35 构建工具。

```powershell
cd android-app
.\build.ps1 -SdkRoot "D:\Android\Sdk"
```

调试包输出：

```text
android-app\build\music_decode-debug.apk
```

正式包使用仓库外的签名密钥，并通过环境变量注入密钥路径、别名和密码：

```powershell
.\build.ps1 -SdkRoot "D:\Android\Sdk" -Configuration release -VersionCode 1 -VersionName "1.0.0"
```

正式包输出为 `android-app\build\music_decode-release.apk`。签名变量说明见 `android-app/README.md`。

## Windows 构建

需要 CMake、Visual Studio C++ 工具链和 TagLib。示例：

```powershell
cmake -S . -B build -G Ninja -DCMAKE_BUILD_TYPE=Release
cmake --build build --config Release
```

生成的可执行文件名为 `music_decode.exe`。

## 第三方组件

本项目整合了 NCM、QMC、KGM/KGMA/VPR 和 KGG 相关实现。第三方来源与许可证见 `THIRD_PARTY_NOTICES.md` 和 `licenses` 目录。

其中 Windows 版 KGG 助手基于 GPLv3 项目构建；分发包含该助手的 Windows 包时，需要遵守 GPLv3 并提供相应源码。
