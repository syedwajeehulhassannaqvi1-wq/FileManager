# fmplayer

Our own player library for File Manager. Written for this project, no third-party code.
The player engine that uses it is in `app/src/main/java/com/wajeeh/fmengine` (it needs Android, so it lives in the app).

## What is in this library (pure Java 8, no Android classes)
- `SubtitleParser`, `SubtitleTrack`, `SubtitleCue`: read `.srt`, `.vtt` and `.ass` / `.ssa` subtitle files and the subtitle
  samples inside mkv / mp4 files. Tags, style codes and drawings are removed; two subtitles at the same time are shown together.
- `TextDecoding`: finds UTF-8, UTF-16 (with or without a mark) and old Arabic / Urdu files (Windows-1256) by itself, or uses
  the encoding that the user chose.
- `SubtitleFinder`: finds `movie.srt`, `movie.en.srt` ... next to `movie.mkv`.
- `FmEqualizer`: 5 band equalizer with 12 presets (works on any phone, does not need the phone's audio effects).
- `FmTimeStretch`: speed change without pitch change (WSOLA), streaming, any speed from 0.1x to 10x.
- `FmPcm`: any PCM type to 16 bit, 3 to 8 channel sound down to stereo.
- `LangNames`: "urd" gives "Urdu".

## The engine in the app (`com.wajeeh.fmengine`)
`FmPlayer` reads files with Android's `MediaExtractor`, decodes with `MediaCodec`, plays with `AudioTrack`, and does the clock,
picture / sound synchronisation, seeking, speed, delays, audio and subtitle tracks itself.
`FmVideoLayout` shows the picture (best fit, stretch, fill, 16:9, 4:3, original) and the subtitle text.
Formats that play = formats the phone's decoders understand (mp4, mkv, webm, 3gp, ts, mp3, aac, flac, ogg, opus, wav ...).

## Tests
`sh run_tests.sh` (needs only Java). Subtitles (67 checks) and equalizer, PCM, time stretch (385 checks):
- every subtitle format with tags, Urdu / Arabic text, broken files, 20000 random time look-ups against a plain search,
- text in UTF-8 / UTF-16 / Windows-1256 / Windows-1252,
- equalizer gains measured with sine waves, no wrap-around, channels do not mix, any piece size gives the same result,
- speed change from 0.25x to 4x at 22, 44.1 and 48 kHz: right length, same pitch, same loudness, no clicks,
  the same result for any chunk size, speed changes while running, mono and 6 channels, 10 minutes of sound in about 1 second.

## Editor (added with the video editor)
- `EditMath`: size of the new video (never bigger, always even), bitrate, and the new time of every picture when clips are
  put together or the speed changes.
- `FmAudioConvert`: number of channels. `FmResampler`: sample rate (exact whole number positions, same result for any chunk size).
- The editor engine itself is `app/src/main/java/com/wajeeh/fmedit` (`MediaTranscoder`, `GlBridge`): decodes with MediaCodec, scales
  pictures with OpenGL ES, encodes H.264 + AAC with MediaCodec and writes MP4 with MediaMuxer. Features: trim, delete between
  markers, join audio files, speed change (voice keeps its pitch), reduce video size and bitrate, mute (copies the picture as it is).

## Picture changes (Media Studio)
`FrameGeometry` works out turning, mirroring, cutting the shape and fitting videos of different sizes when they are
joined. `GeometryTests` checks it. The drawing itself (`GlBridge`) needs a phone to test.
