import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.ptr.IntByReference;
import com.sun.jna.win32.StdCallLibrary;
import org.bytedeco.javacpp.BytePointer;
import org.bytedeco.javacpp.Loader;
import org.bytedeco.opencv.global.opencv_core;
import org.bytedeco.opencv.global.opencv_imgproc;
import org.bytedeco.opencv.global.opencv_videoio;
import org.bytedeco.opencv.opencv_core.Mat;
import org.bytedeco.opencv.opencv_core.Rect;
import org.bytedeco.opencv.opencv_core.Size;
import org.bytedeco.opencv.opencv_videoio.VideoCapture;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Locale;

/**
 * Play a local video as ASCII art in Windows CMD / Windows Terminal.
 * Requires JavaCV (org.bytedeco:javacv-platform) and JNA (net.java.dev.jna:jna).
 */
final class AsciiVideoPlayer {

    private static final int ENABLE_VIRTUAL_TERMINAL_PROCESSING = 0x0004;
    private static final int STD_OUTPUT_HANDLE = -11;

    private interface Kernel32 extends StdCallLibrary {
        Kernel32 INSTANCE = Native.load("kernel32", Kernel32.class);
        Pointer GetStdHandle(int nStdHandle);
        boolean GetConsoleMode(Pointer hConsoleHandle, IntByReference lpMode);
        boolean SetConsoleMode(Pointer hConsoleHandle, int dwMode);
    }

    private record Config(
            String video,
            Integer width,
            double speed,
            double aspect,
            String chars,
            boolean invert,
            boolean fill,
            boolean mono
    ) {}

    private record Layout(int cols, int rows, int w, int h) {}

    private record RenderResult(String art, Layout layout) {}

    private static final class ConsoleScreen implements AutoCloseable {
        private Pointer handle;
        private Integer restoreMode;
        private final PrintStream out;

        ConsoleScreen(PrintStream out) {
            this.out = out;
            if (isWindows() && System.console() != null) {
                Kernel32 k32 = Kernel32.INSTANCE;
                this.handle = k32.GetStdHandle(STD_OUTPUT_HANDLE);
                IntByReference mode = new IntByReference();
                if (!k32.GetConsoleMode(handle, mode)) {
                    throw new IllegalStateException("Please run this in Windows Terminal or modern Windows CMD.");
                }
                int original = mode.getValue();
                if (!k32.SetConsoleMode(handle, original | ENABLE_VIRTUAL_TERMINAL_PROCESSING)) {
                    throw new IllegalStateException("Please run this in Windows Terminal or modern Windows CMD.");
                }
                this.restoreMode = original;
            }
            out.print("\033[?1049h\033[?25l\033[2J");
            out.flush();
        }

        @Override
        public void close() {
            out.print("\033[0m\033[?25h\033[?1049l");
            out.flush();
            if (restoreMode != null && handle != null) {
                Kernel32.INSTANCE.SetConsoleMode(handle, restoreMode);
            }
        }

        private static boolean isWindows() {
            return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
        }
    }

    private static int[] terminalSize() {
        int cols = parseEnvPositive("COLUMNS", 120);
        int rows = parseEnvPositive("LINES", 35);
        return new int[]{Math.max(1, cols), Math.max(1, rows)};
    }

    private static int parseEnvPositive(String key, int fallback) {
        String val = System.getenv(key);
        if (val == null) return fallback;
        try {
            int n = Integer.parseInt(val.trim());
            return n > 0 ? n : fallback;
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private static byte[] buildPalette(String chars, boolean invert) {
        String ordered = invert ? new StringBuilder(chars).reverse().toString() : chars;
        byte[] src = ordered.getBytes(StandardCharsets.US_ASCII);
        byte[] palette = new byte[256];
        for (int i = 0; i < 256; i++) {
            int idx = (int) Math.round((i / 255.0) * (src.length - 1));
            palette[i] = src[idx];
        }
        return palette;
    }

    private static double percentile(byte[] gray, double p) {
        int[] hist = new int[256];
        for (byte b : gray) {
            hist[b & 0xFF]++;
        }
        double target = (p / 100.0) * (gray.length - 1);
        int cumulative = 0;
        for (int i = 0; i < 256; i++) {
            cumulative += hist[i];
            if (cumulative >= target) {
                return i;
            }
        }
        return 255.0;
    }

    private static RenderResult render(
            Mat frame,
            byte[] palette,
            Config cfg,
            double[] levels,
            byte[] gammaLut
    ) {
        int[] term = terminalSize();
        int cols = term[0];
        int rows = term[1];
        int limit = cfg.width() != null ? Math.min(cfg.width(), cols) : cols;

        int h = frame.rows();
        int w = frame.cols();

        Mat working = frame;
        int targetW;
        int targetH;

        if (cfg.fill()) {
            double ratio = limit / (rows * cfg.aspect());
            int cw = Math.min(w, Math.max(1, (int) Math.round(h * ratio)));
            int ch = Math.min(h, Math.max(1, (int) Math.round(w / ratio)));
            int x = (w - cw) / 2;
            int y = (h - ch) / 2;
            working = new Mat(frame, new Rect(x, y, cw, ch));
            targetW = limit;
            targetH = rows;
        } else {
            double scale = Math.min((double) limit / w, (cfg.aspect() * rows) / h);
            targetW = Math.max(1, (int) Math.round(w * scale));
            targetH = Math.max(1, (int) Math.round((h * scale) / cfg.aspect()));
        }

        int left = (cols - targetW) / 2;
        int top = (rows - targetH) / 2;

        Mat small = new Mat();
        opencv_imgproc.resize(working, small, new Size(targetW, targetH), 0, 0, opencv_imgproc.INTER_AREA);

        Mat grayMat = new Mat();
        opencv_imgproc.cvtColor(small, grayMat, opencv_imgproc.COLOR_BGR2GRAY);

        byte[] gray = new byte[targetW * targetH];
        grayMat.data().get(gray);

        double low = percentile(gray, 1.0);
        double high = percentile(gray, 99.0);
        double targetLow = Math.min(low, 65.0);
        double targetHigh = Math.max(high, 190.0);

        if (levels[0] >= 0) {
            levels[0] = 0.85 * levels[0] + 0.15 * targetLow;
            levels[1] = 0.85 * levels[1] + 0.15 * targetHigh;
        } else {
            levels[0] = targetLow;
            levels[1] = targetHigh;
        }
        low = levels[0];
        high = levels[1];

        Mat blur = new Mat();
        opencv_imgproc.GaussianBlur(grayMat, blur, new Size(5, 5), 1.0);

        Mat sharpMat = new Mat();
        opencv_core.addWeighted(grayMat, 1.75, blur, -0.75, 0.0, sharpMat);

        byte[] sharp = new byte[targetW * targetH];
        sharpMat.data().get(sharp);

        int[] toneLut = new int[256];
        double denom = Math.max(1e-6, high - low);
        for (int i = 0; i < 256; i++) {
            double norm = Math.min(1.0, Math.max(0.0, (i - low) / denom));
            toneLut[i] = (int) Math.rint(255.0 * Math.pow(norm, 0.85));
        }

        byte[] bgr = null;
        if (!cfg.mono()) {
            Mat rgbMat = new Mat();
            Mat lutMat = new Mat(1, 256, opencv_core.CV_8U, new BytePointer(gammaLut));
            opencv_imgproc.cvtColor(small, rgbMat, opencv_imgproc.COLOR_BGR2RGB);
            // Apply per-channel gamma via LUT in Java loop if needed; here we read raw BGR directly.
            bgr = new byte[targetW * targetH * 3];
            small.data().get(bgr);
            lutMat.close();
            rgbMat.close();
        }

        StringBuilder sb = new StringBuilder(targetH * (targetW * (cfg.mono() ? 1 : 24) + 16));
        for (int row = 0; row < targetH; row++) {
            sb.append("\033[").append(top + row + 1).append(';').append(left + 1).append('H');
            if (cfg.mono()) {
                for (int col = 0; col < targetW; col++) {
                    int sVal = sharp[row * targetW + col] & 0xFF;
                    char glyph = (char) (palette[toneLut[sVal]] & 0xFF);
                    sb.append(glyph);
                }
            } else {
                for (int col = 0; col < targetW; col++) {
                    int idx = row * targetW + col;
                    int sVal = sharp[idx] & 0xFF;
                    char glyph = (char) (palette[toneLut[sVal]] & 0xFF);
                    if (glyph == ' ') {
                        sb.append(' ');
                    } else {
                        int b = gammaLut[bgr[idx * 3] & 0xFF] & 0xFF;
                        int g = gammaLut[bgr[idx * 3 + 1] & 0xFF] & 0xFF;
                        int r = gammaLut[bgr[idx * 3 + 2] & 0xFF] & 0xFF;
                        sb.append("\033[38;2;").append(r).append(';').append(g).append(';').append(b).append('m')
                          .append(glyph);
                    }
                }
            }
        }
        sb.append("\033[0m");

        small.release();
        grayMat.release();
        blur.release();
        sharpMat.release();
        if (working != frame) {
            working.release();
        }

        return new RenderResult(sb.toString(), new Layout(cols, rows, targetW, targetH));
    }

    private static byte[] buildGammaLut(double gamma) {
        byte[] lut = new byte[256];
        for (int i = 0; i < 256; i++) {
            lut[i] = (byte) Math.rint(255.0 * Math.pow(i / 255.0, gamma));
        }
        return lut;
    }

    private static void play(Config cfg) throws IOException {
        byte[] palette = buildPalette(cfg.chars(), cfg.invert());
        byte[] gammaLut = buildGammaLut(0.7);

        VideoCapture video = new VideoCapture(cfg.video());
        Mat frame = new Mat();
        try {
            if (!video.isOpened() || !video.read(frame) || frame.empty()) {
                throw new IllegalStateException("Cannot read video. Check the file path and video format.");
            }
            double fps = video.get(opencv_videoio.CAP_PROP_FPS);
            if (Double.isNaN(fps) || Double.isInfinite(fps) || fps <= 0) {
                fps = 30.0;
            }

            PrintStream out = new PrintStream(new BufferedOutputStream(System.out, 1 << 18), false, StandardCharsets.UTF_8);
            try (ConsoleScreen ignored = new ConsoleScreen(out)) {
                double intervalNanos = 1_000_000_000.0 / (fps * cfg.speed());
                long deadline = System.nanoTime();
                double[] levels = new double[]{-1.0, -1.0};
                Layout previous = null;

                boolean ok = true;
                while (ok) {
                    RenderResult result = render(frame, palette, cfg, levels, gammaLut);
                    sleepUntil(deadline);
                    deadline = Math.max(deadline + (long) intervalNanos, System.nanoTime() + (long) (intervalNanos * 0.9));

                    if (!result.layout().equals(previous)) {
                        out.print("\033[2J");
                        previous = result.layout();
                    }
                    out.print(result.art());
                    out.flush();

                    ok = video.read(frame) && !frame.empty();
                }
                sleepUntil(deadline);
            }
        } finally {
            frame.release();
            video.release();
        }
    }

    private static void sleepUntil(long deadlineNanos) {
        long remaining = deadlineNanos - System.nanoTime();
        if (remaining <= 0) return;
        long millis = remaining / 1_000_000L;
        int nanos = (int) (remaining % 1_000_000L);
        try {
            Thread.sleep(millis, nanos);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static Config parseArgs(String[] args) {
        String video = null;
        Integer width = null;
        double speed = 0.5;
        double aspect = 2.0;
        String chars = " .:;i!+*oxOX#%MW@";
        boolean invert = false;
        boolean fill = false;
        boolean mono = false;

        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--width" -> width = Integer.parseInt(args[++i]);
                case "--speed" -> speed = Double.parseDouble(args[++i]);
                case "--aspect" -> aspect = Double.parseDouble(args[++i]);
                case "--chars" -> chars = args[++i];
                case "--invert" -> invert = true;
                case "--fill" -> fill = true;
                case "--mono" -> mono = true;
                default -> {
                    if (args[i].startsWith("-")) {
                        throw new IllegalArgumentException("Unknown option: " + args[i]);
                    }
                    video = args[i];
                }
            }
        }

        if (!Double.isFinite(speed) || speed <= 0 || !Double.isFinite(aspect) || aspect <= 0) {
            throw new IllegalArgumentException("Speed and aspect must be positive finite numbers.");
        }
        boolean asciiPrintable = chars.chars().allMatch(c -> c < 128 && !Character.isISOControl(c));
        if ((width != null && width < 1) || chars.length() < 2 || !asciiPrintable) {
            throw new IllegalArgumentException("Use a positive width and at least two printable ASCII characters.");
        }

        if (video == null) {
            Path local = Paths.get("video.mp4");
            video = Files.isRegularFile(local) ? local.toString() : local.toString();
        }
        return new Config(video, width, speed, aspect, chars, invert, fill, mono);
    }

    public static void main(String[] args) {
        Loader.load(opencv_core.class);
        try {
            Config cfg = parseArgs(args);
            play(cfg);
        } catch (Exception e) {
            System.err.println(e.getMessage());
            System.exit(1);
        }
    }
}
