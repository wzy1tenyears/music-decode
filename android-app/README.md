# music_decode Android App

这是 `music_decode` 的纯 Java Android 版，不依赖 Android Studio、Gradle Android 插件或 NDK。

## 功能

- 选择一个或多个加密音乐文件
- 递归扫描文件夹并自动识别格式
- 选择输出目录
- 多线程批量转换
- 支持 NCM、QMC3/QMC0/QMCFLAC/QMCOGG、KGM/KGMA/VPR、加密 FLAC
- 自动保留已有音频元数据；NCM 会写入标题、歌手、专辑和封面
- KGM 掩码仅首次遇到酷狗格式时解压到应用内部缓存

KGG 可以被识别，但它依赖 Windows 酷狗音乐客户端的本机密钥缓存，Android 版无法自动取得该密钥。需要处理 `.kgg` 时，请先在 Windows 酷狗客户端播放一次文件，再使用 Windows 版 `music_decode.exe` 解码。

## 调试构建

```powershell
cd android-app
.\build.ps1 -SdkRoot "D:\Android\Sdk"
```

输出：

```text
android-app\build\music_decode-debug.apk
```

调试签名保存在被 Git 忽略的 `.signing` 目录中，因此重复构建可以覆盖安装。

## 正式构建

正式包必须使用仓库外的稳定签名密钥。构建前，将以下变量注入当前进程：

- `MUSIC_DECODE_RELEASE_KEYSTORE`：密钥库完整路径
- `MUSIC_DECODE_KEY_ALIAS`：签名密钥别名
- `MUSIC_DECODE_STORE_PASSWORD`：密钥库密码
- `MUSIC_DECODE_KEY_PASSWORD`：签名密钥密码

```powershell
.\build.ps1 -SdkRoot "D:\Android\Sdk" -Configuration release -VersionCode 1 -VersionName "1.0.0"
```

输出：

```text
android-app\build\music_decode-release.apk
```

## 安装

```powershell
adb install -r .\build\music_decode-release.apk
```
