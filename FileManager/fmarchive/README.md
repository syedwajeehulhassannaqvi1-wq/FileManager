# fmarchive

Our own archive library, written for this project.

- `ZipReader` reads zip files, including ZipCrypto and WinZip AES passwords.
- `ZipPlainWriter` writes ordinary zips; `ZipAesWriter` writes AES-256 password zips (`ZipAesCtr` is shared).

Tests: `sh run_tests.sh`
