# ASCII Video Player

A Java terminal video player that decodes local video files with OpenCV (JavaCV) and renders them as 24-bit true-color or monochrome ASCII art in Windows Terminal and modern Windows CMD.

## Features

- **24-Bit True-Color & Monochrome Rendering**: Emits ANSI 24-bit RGB escape sequences (`\033[38;2;r;g;bm`) with gamma correction by default, or plain ASCII with `--mono`.
- **Adaptive Contrast & Sharpening**: Applies smoothed 1st–99th percentile contrast stretching, tone mapping, and unsharp-mask sharpening for clearer edges at low character resolutions.
- **Flexible Viewport Scaling**: Automatically fits the video to the terminal dimensions (`COLUMNS` / `LINES`, defaulting to `120x35`) or center-crops to fill the screen with `--fill`.
- **Windows Console Integration**: Uses JNA (`kernel32`) to enable `ENABLE_VIRTUAL_TERMINAL_PROCESSING` and renders inside the alternate screen buffer, restoring the console mode and cursor on exit.

## Requirements

- **Java 17+**
- **Maven** (or pre-resolved dependencies in `cp.txt`):
  - `org.bytedeco:javacv-platform:1.5.11`
  - `net.java.dev.jna:jna:5.15.0`
- **Windows Terminal** or modern **Windows CMD** (or another ANSI-capable terminal)

## Build & Run

### 1. Generate the runtime classpath (if using Maven)

```cmd
mvn compile
mvn dependency:build-classpath -Dmdep.outputFile=cp.txt
```

### 2. Compile `AsciiVideoPlayer.java`

In **Windows CMD**:

```cmd
for /f "delims=" %i in (cp.txt) do javac -cp "%i" -d target\classes AsciiVideoPlayer.java
```

In **PowerShell**:

```powershell
$cp = (Get-Content -Raw cp.txt).Trim()
javac -cp $cp -d target\classes AsciiVideoPlayer.java
```

### 3. Run in Windows CMD

```cmd
for /f "delims=" %i in (cp.txt) do java -cp "target\classes;%i" AsciiVideoPlayer
```

In **PowerShell**:

```powershell
$cp = (Get-Content -Raw cp.txt).Trim()
java -cp "target\classes;$cp" AsciiVideoPlayer
```

> **Tip:** Set `COLUMNS` and `LINES` environment variables if you want to override the default `120x35` terminal dimensions.

## CLI Options

| Option | Type | Default | Description |
| --- | --- | --- | --- |
| `[video]` | `String` | `video.mp4` | Path to the video file to play |
| `--width` | `int` | Terminal width (`120` fallback) | Maximum output width in columns |
| `--speed` | `double` | `0.5` | Playback speed multiplier (`> 0`) |
| `--aspect` | `double` | `2.0` | Character cell height-to-width aspect ratio (`> 0`) |
| `--chars` | `String` | `" .:;i!+*oxOX#%MW@"` | Printable ASCII ramp (at least 2 characters) |
| `--invert` | flag | `false` | Reverse the character brightness ramp |
| `--fill` | flag | `false` | Center-crop and fill the terminal instead of fitting |
| `--mono` | flag | `false` | Render monochrome ASCII without ANSI color codes |

## Examples

Play `video.mp4` at normal (`1.0x`) speed, filling the terminal:

```cmd
for /f "delims=" %i in (cp.txt) do java -cp "target\classes;%i" AsciiVideoPlayer --speed 1.0 --fill
```

Play a custom video in monochrome with inverted brightness:

```cmd
for /f "delims=" %i in (cp.txt) do java -cp "target\classes;%i" AsciiVideoPlayer path\to\clip.mp4 --mono --invert --speed 1.0
```
