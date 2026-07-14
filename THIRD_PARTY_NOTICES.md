# Third-Party Notices

## qmc-decoder

- Project: https://github.com/Presburger/qmc-decoder
- License: MIT
- Copyright: 2019 Presburger
- Local license copy: `licenses/qmc-decoder-MIT.txt`

The QMC seed stream algorithm is adapted from this project.

## unlock-music KGM implementation

- Project: https://github.com/ix64/unlock-music
- License: BSD 3-Clause
- Copyright: ix64

The KGM/VPR header detection, keys and mask transform are adapted from the
KGM implementation in this project.

## XZ Embedded

- Project: https://github.com/tukaani-project/xz-embedded
- License: 0BSD
- Local license copy: `licenses/xz-embedded-0BSD.txt`

XZ Embedded is used to decompress the bundled `kgm.mask` resource at runtime.

## Kugo Music Converter Modpacks

The KGG helper is built from:

- Project: https://github.com/skxxxkx666/Kugo-Music-Converter
- License: GPLv3
- Local license copy: `licenses/Kugo-Music-Converter-GPL-3.0.txt`

The Windows executable embeds this helper and extracts it only when a `.kgg`
file is processed. Distributing the combined Windows package requires GPLv3
compliance and corresponding source availability. The corresponding helper
source is included in `third_party/kgg-helper` and is based on upstream commit
`a7836a2` with the `cmd/kggcli` entry point added for `music_decode`.
