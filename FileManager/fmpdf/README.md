# fmpdf

Our own PDF library for File Manager. Written for this project from the PDF specification, no third-party code
(only the zip, hash and AES classes that Java / Android already have). Pure Java 8, so it is tested on a computer.

## What it does
- Opens a PDF: cross reference table, cross reference streams, object streams, hybrid files, linearized files.
  A file with a wrong or missing table (cut, damaged, junk in front) is rebuilt by reading through the whole file.
- Passwords and decryption: RC4 40 and 128 bit (R2, R3), AES-128 (R4), AES-256 (R5 and R6), user and owner password,
  Identity crypt filters, files that open with an empty user password.
- Text of a page (`PdfReader.pageText`): follows fonts, encodings, ToUnicode maps, composite (CID) fonts, form objects,
  word gaps and line breaks, Arabic / Urdu presentation forms and right to left text.
- `PdfReader.saveUnprotectedCopy`: a plain copy that opens without a password (the viewer shows pages with the phone's own renderer).
- Filters: Flate (also cut or damaged data), LZW, ASCII85, ASCIIHex, RunLength, PNG and TIFF predictors.

## Not done (on purpose)
- Pictures are not decoded (the library only reads text and structure). Text inside pictures is read by `Ocr` (English) and `ArabicOcr` (experimental: Arabic / Urdu, clean Naskh print only, no Nastaliq).
- A font that has no ToUnicode map and uses glyph numbers without a known character set gives no text for those letters.
- Security handlers other than the standard password one (certificates) are refused with a clear message.

## Tests
`sh run_tests.sh` (needs only Java). 172 checks with 26 real PDF files in `tests/data` (made by `tests/make_fixtures.py` with reportlab,
qpdf and pypdf): all encryption types with right and wrong passwords, object streams, damaged files, Greek / Cyrillic / Arabic / Urdu text,
forms, 120 pages. The unprotected copies were also checked with `qpdf --check` and `pdftotext`.

## Urdu OCR

- `PageImage`: local black/white limit, straightening, line/border removal, newspaper columns.
- `ArabicOcr`: letter by letter (Naskh). `NastaliqOcr`: whole ligatures with dots, checked against `UrduWords`.
- All code and the word list were written for this project. Letter shapes are drawn at run time with the phone's fonts; no font or model is shipped.
- Test: `tests/ocr/UrduOcrTest.java [nastaliq-font-file]`.
- Not yet verified: real Nastaliq fonts, real book or newspaper scans, the Android build.
