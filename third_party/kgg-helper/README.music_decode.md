# KGG helper source

This directory contains the corresponding source for
`assets/kgg-helper.exe`. It is based on
`skxxxkx666/Kugo-Music-Converter` commit `a7836a2` and is distributed under
GPLv3. The `cmd/kggcli` entry point was added for integration with
`music_decode`.

Build the helper from this directory with Go 1.24.4 or newer:

```powershell
go build -trimpath -ldflags "-s -w" -o ..\..\assets\kgg-helper.exe .\cmd\kggcli
```

The helper is embedded into the Windows executable and extracted only when a
`.kgg` file is processed.
