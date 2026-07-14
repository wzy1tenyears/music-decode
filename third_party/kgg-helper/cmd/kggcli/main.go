package main

import (
	"errors"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"strings"

	"kugo-music-converter/internal/algo/kgg"
	"kugo-music-converter/internal/service"
)

func detectExt(buf []byte) string {
	if len(buf) >= 4 && string(buf[:4]) == "fLaC" {
		return ".flac"
	}
	if len(buf) >= 4 && string(buf[:4]) == "OggS" {
		return ".ogg"
	}
	if len(buf) >= 3 && string(buf[:3]) == "ID3" {
		return ".mp3"
	}
	if len(buf) >= 2 && buf[0] == 0xff && buf[1]&0xe0 == 0xe0 {
		return ".mp3"
	}
	return ".bin"
}

func main() {
	if len(os.Args) != 3 {
		fmt.Fprintln(os.Stderr, "用法: kgg-helper INPUT.kgg OUTPUT_DIR")
		os.Exit(2)
	}

	inputPath, err := filepath.Abs(os.Args[1])
	if err != nil {
		fmt.Fprintln(os.Stderr, err)
		os.Exit(2)
	}
	outputDir, err := filepath.Abs(os.Args[2])
	if err != nil {
		fmt.Fprintln(os.Stderr, err)
		os.Exit(2)
	}
	if err := os.MkdirAll(outputDir, 0o755); err != nil {
		fmt.Fprintln(os.Stderr, err)
		os.Exit(2)
	}

	exePath, _ := os.Executable()
	baseDir := filepath.Dir(exePath)
	dbStatus := service.DetectKGMusicDB(baseDir)
	dbPath := ""
	if dbStatus.Found {
		dbPath = dbStatus.Path
	}
	provider := kgg.TryKeyProviders(dbPath, "", filepath.Dir(inputPath))
	if provider == nil {
		fmt.Fprintln(os.Stderr, "缺少解密密钥：未找到 KGMusicV3.db 或 kgg.key。请先用酷狗音乐客户端播放一次该文件，再重新解码。")
		os.Exit(10)
	}

	file, err := os.Open(inputPath)
	if err != nil {
		fmt.Fprintln(os.Stderr, err)
		os.Exit(2)
	}
	decoder, err := kgg.NewDecoder(&kgg.DecoderParams{Reader: file, Path: inputPath}, provider)
	if err != nil {
		_ = file.Close()
		if errors.Is(err, kgg.ErrKeyNotFound) || strings.Contains(err.Error(), "key not found") {
			fmt.Fprintln(os.Stderr, "缺少解密密钥：请先用酷狗音乐客户端完整播放一次该文件，等待密钥写入缓存后再重试。")
			os.Exit(11)
		}
		fmt.Fprintln(os.Stderr, err)
		os.Exit(3)
	}
	defer decoder.Close()

	first := make([]byte, 1024*1024)
	n, readErr := decoder.Read(first)
	if n == 0 && readErr != nil {
		fmt.Fprintln(os.Stderr, readErr)
		os.Exit(3)
	}

	outputPath := filepath.Join(outputDir,
		strings.TrimSuffix(filepath.Base(inputPath), filepath.Ext(inputPath))+detectExt(first[:n]))
	output, err := os.Create(outputPath)
	if err != nil {
		fmt.Fprintln(os.Stderr, err)
		os.Exit(2)
	}
	if _, err := output.Write(first[:n]); err != nil {
		_ = output.Close()
		fmt.Fprintln(os.Stderr, err)
		os.Exit(3)
	}
	if _, err := io.Copy(output, decoder); err != nil {
		_ = output.Close()
		fmt.Fprintln(os.Stderr, err)
		os.Exit(3)
	}
	if err := output.Close(); err != nil {
		fmt.Fprintln(os.Stderr, err)
		os.Exit(3)
	}

	fmt.Println("OUTPUT=" + outputPath)
}
