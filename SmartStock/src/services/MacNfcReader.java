package services;

import com.sun.jna.platform.mac.IOKit;
import com.sun.jna.platform.mac.IOKitUtil;
import services.PcscNfcService.NoCardPresentException;
import services.PcscNfcService.ReadResult;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Locale;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Apple's PC/SC framework can terminate the calling JVM during reader discovery
 * or wake. Keep it out of Swing and send badge data only through private pipes.
 */
final class MacNfcReader {
    enum Operation { PROBE, READ, WRITE, PREPARE }
    private static final int OK = 0, NO_CARD = 1, ERROR = 2, KEY_RULE = 3;
    private static final ReentrantLock ACCESS = new ReentrantLock();
    private static final ScheduledExecutorService WATCHDOG = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread t = new Thread(task, "smartstock-reader-watchdog");
        t.setDaemon(true);
        return t;
    });
    private static Process worker;
    private static long retryAfter;

    private MacNfcReader() { }

    static boolean hasReader() {
        if (!ACCESS.tryLock()) return false;
        try {
            if (!Boolean.getBoolean("smartstock.mac.nfc.nonUsb") && !usbReaderPresent()) {
                stop();
                return false;
            }
            return Boolean.parseBoolean(request(Operation.PROBE, Duration.ZERO, "").payload());
        } catch (Exception unavailable) {
            return false;
        } finally {
            ACCESS.unlock();
        }
    }

    private static boolean usbReaderPresent() {
        try {
            IOKit.IOIterator devices = IOKitUtil.getMatchingServices("IOUSBHostInterface");
            if (devices == null) return false;
            try {
                IOKit.IORegistryEntry entry;
                while ((entry = devices.next()) != null) {
                    try {
                        if (readerInterface(entry.getIntegerProperty("bInterfaceClass"), entry.getName())) return true;
                    } finally {
                        entry.release();
                    }
                }
            } finally {
                devices.release();
            }
            return false;
        } catch (LinkageError | RuntimeException unavailable) {
            // If IOKit is unavailable, the isolated PC/SC probe is still safe.
            return true;
        }
    }

    static boolean readerInterface(Integer interfaceClass, String name) {
        // kUSBChipSmartCardInterfaceClass, including composite CCID devices.
        if (Integer.valueOf(11).equals(interfaceClass)) return true;
        String label = name == null ? "" : name.toUpperCase(Locale.ROOT);
        return label.contains("ACR122") || label.contains("CCID");
    }

    static ReadResult request(Operation operation, Duration timeout, String value) throws Exception {
        if (!ACCESS.tryLock()) throw new IllegalStateException("The NFC reader is busy.");
        try {
            if (worker != null && !worker.isAlive()) {
                stop();
                retryAfter = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
            }
            if (retryAfter != 0 && System.nanoTime() - retryAfter < 0) {
                throw new IllegalStateException("The NFC reader is restarting. Try again shortly.");
            }
            if (worker == null) {
                Path java = Path.of(System.getProperty("java.home"), "bin", "java");
                worker = new ProcessBuilder(java.toString(), "-Xmx48m", "-Djava.awt.headless=true",
                        "-XX:-CreateCoredumpOnCrash", "-cp", System.getProperty("java.class.path"),
                        MacNfcReader.class.getName()).redirectError(ProcessBuilder.Redirect.DISCARD).start();
            }
            Process active = worker;
            var deadline = WATCHDOG.schedule(() -> active.destroyForcibly(),
                    timeout.toMillis() + 5000, TimeUnit.MILLISECONDS);
            try {
                var out = new DataOutputStream(active.getOutputStream());
                out.writeUTF(operation.name());
                out.writeLong(timeout.toMillis());
                out.writeUTF(value);
                out.flush();
                var input = new DataInputStream(active.getInputStream());
                ReadResult result = reply(input);
                // The helper JVM has its own nanoTime origin. Transfer only elapsed time.
                if (operation == Operation.READ) {
                    long elapsed = input.readLong();
                    return new ReadResult(result.payload(), result.cardUid(), System.nanoTime() - elapsed);
                }
                return result;
            } finally {
                deadline.cancel(false);
            }
        } catch (IOException unavailable) {
            stop();
            retryAfter = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
            // Never repeat a write if the reader failed before acknowledging it.
            throw new IOException("The NFC reader stopped responding. Check the card before retrying.", unavailable);
        } finally {
            ACCESS.unlock();
        }
    }

    private static void stop() {
        if (worker != null) worker.destroyForcibly();
        worker = null;
    }

    static ReadResult reply(DataInputStream in) throws IOException, ServerStoreKeyService.Rule {
        return switch (in.readUnsignedByte()) {
            case OK -> new ReadResult(in.readUTF(), in.readUTF());
            case NO_CARD -> throw new NoCardPresentException(in.readUTF());
            case ERROR -> throw new IllegalStateException(in.readUTF());
            case KEY_RULE -> throw new ServerStoreKeyService.Rule(in.readInt(), in.readUTF(), in.readUTF());
            default -> throw new IOException("Invalid NFC reader response.");
        };
    }

    /** A single helper serves successive polls while the reader is connected. */
    public static void main(String[] args) throws IOException {
        ProcessHandle.current().parent().ifPresent(parent ->
                parent.onExit().thenRun(() -> Runtime.getRuntime().halt(0)));
        var in = new DataInputStream(System.in);
        var out = new DataOutputStream(System.out);
        while (true) {
            Operation operation;
            try {
                operation = Operation.valueOf(in.readUTF());
            } catch (EOFException closed) {
                return;
            }
            Duration timeout = Duration.ofMillis(in.readLong());
            String value = in.readUTF();
            try {
                ReadResult result = switch (operation) {
                    case PROBE -> new ReadResult(Boolean.toString(PcscNfcService.hasLocalReader()), "");
                    case READ -> PcscNfcService.readLocal(timeout);
                    case WRITE -> new ReadResult(PcscNfcService.writeLocal(value), "");
                    case PREPARE -> new ReadResult(PcscNfcService.prepareLocal(value), "");
                };
                out.writeByte(OK);
                out.writeUTF(result.payload());
                out.writeUTF(result.cardUid());
                if (operation == Operation.READ) out.writeLong(System.nanoTime() - result.detectedNanos());
            } catch (NoCardPresentException absent) {
                out.writeByte(NO_CARD);
                out.writeUTF(absent.getMessage());
            } catch (ServerStoreKeyService.Rule rejected) {
                out.writeByte(KEY_RULE);
                out.writeInt(rejected.status);
                out.writeUTF(rejected.code);
                out.writeUTF(rejected.getMessage());
            } catch (Exception failed) {
                out.writeByte(ERROR);
                out.writeUTF(failed.getMessage() == null ? "The NFC operation failed." : failed.getMessage());
            }
            out.flush();
        }
    }
}
