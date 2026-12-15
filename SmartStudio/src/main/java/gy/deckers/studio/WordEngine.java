package gy.deckers.studio;

import com.google.gson.*;
import java.awt.image.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import publishing.PublicationFiles;

/** One isolated native session per open document. Call from the serial editor executor. */
final class WordEngine implements AutoCloseable {
    private static final Gson JSON = new Gson();
    private static final ScheduledExecutorService WATCHDOG = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r,"Word engine watchdog");
        t.setDaemon(true);
        return t;
    });
    private final Path directory;
    private Process process;
    private InputStream input;
    private OutputStream output;
    private final Consumer<JsonObject> events;
    private final JsonObject initial;

    static Path runtime() {
        String override = System.getProperty("smartstudio.word.program");
        if (override != null) return Path.of(override).toAbsolutePath();
        Path bundled = Path.of(System.getProperty("java.home")).resolveSibling("documents").resolve("program");
        if (Files.isRegularFile(bundled.resolve("python.exe"))) return bundled;
        Path converter = PublisherConverter.find();
        return converter == null ? bundled : converter.toAbsolutePath().getParent();
    }

    WordEngine(byte[] source, boolean legacy, Consumer<JsonObject> listener) throws IOException {
        events = listener;
        Path program = runtime();
        if (!Files.isRegularFile(program.resolve("python.exe")) || !Files.isRegularFile(program.resolve("mergedlo.dll")))
            throw new IOException("The Documents engine is missing. Repair the SmartStudio installation.");
        directory = Files.createTempDirectory("SmartStudio-Word-");
        try {
            if (source != null) {
                if (source.length == 0 || source.length > PublicationFiles.MAX_BYTES)
                    throw new IOException("Choose a Word file up to 48 MiB.");
                Files.write(directory.resolve(legacy ? "input.doc" : "input.docx"), source);
            }
            try (var script = WordEngine.class.getResourceAsStream("word_engine.py")) {
                if (script == null) throw new IOException("Document worker is missing.");
                Files.copy(script,directory.resolve("word_engine.py"));
            }
            var fonts=SharedFontLibrary.documentFonts();
            if(!fonts.isEmpty())Files.writeString(directory.resolve("fonts.json"),JSON.toJson(fonts.stream().map(Path::toString).toList()));
            // Own the interpreter process directly. The Windows launcher otherwise
            // leaves a separate interpreter holding the profile on cancellation.
            Path python = program.resolve("python-core-3.13.15");
            var builder = new ProcessBuilder(python.resolve("bin/python.exe").toString(),"-s","-B","-u","word_engine.py")
                    .directory(directory.toFile()).redirectError(ProcessBuilder.Redirect.DISCARD);
            var env = builder.environment();
            env.put("PYTHONHOME",python.toString());
            env.put("PYTHONPATH",program+";"+python.resolve("lib")+";"+python.resolve("lib/site-packages"));
            env.put("UNO_PATH",program.toString());
            env.put("URE_BOOTSTRAP","vnd.sun.star.pathname:"+program.resolve("fundamental.ini"));
            env.put("PATH",program+";"+env.get("PATH"));
            process = builder.start();
            input = new BufferedInputStream(process.getInputStream());
            output = process.getOutputStream();
            initial = exchange(null).header();
        } catch (Exception failure) {
            close();
            throw failure;
        }
    }

    JsonObject initial() {return initial;}
    record Response(JsonObject header,byte[] data) {}

    Response request(String op,Object... pairs) throws IOException {
        var message = new JsonObject();
        message.addProperty("op",op);
        for (int i=0;i<pairs.length;i+=2) message.add((String)pairs[i],JSON.toJsonTree(pairs[i+1]));
        return exchange(message);
    }

    private Response exchange(JsonObject message) throws IOException {
        var timeout = WATCHDOG.schedule(this::terminate,90,TimeUnit.SECONDS);
        try {
            if (message != null) {
                output.write((JSON.toJson(message)+"\n").getBytes(StandardCharsets.UTF_8));
                output.flush();
            }
            var buffer = new ByteArrayOutputStream();
            for (int b; (b=input.read())!='\n';) {
                if (b<0) throw new EOFException("Document engine stopped. Reopen the latest draft.");
                if (buffer.size()>16*1024*1024) throw new IOException("Editor response too large.");
                buffer.write(b);
            }
            var header = JsonParser.parseString(buffer.toString(StandardCharsets.UTF_8)).getAsJsonObject();
            int size = header.get("length").getAsInt();
            if (size<0 || size>128*1024*1024) throw new IOException("Invalid document size.");
            byte[] data = input.readNBytes(size);
            if (data.length!=size) throw new EOFException("Incomplete document response.");
            if (header.has("error")) throw new IOException(header.get("error").getAsString());
            var updates = header.getAsJsonObject("events");
            if (!updates.isEmpty()) events.accept(updates);
            return new Response(header,data);
        } finally {
            timeout.cancel(false);
        }
    }

    BufferedImage render(int x,int y,int width,int height,int px,int py) throws IOException {
        var response = request("render","args",new int[]{x,y,width,height,px,py});
        var image = new BufferedImage(px,py,BufferedImage.TYPE_INT_ARGB_PRE);
        int[] pixels = ((DataBufferInt)image.getRaster().getDataBuffer()).getData();
        byte[] src = response.data();
        if (src.length!=pixels.length*4) throw new IOException("Incomplete document image.");
        boolean bgra = response.header().get("mode").getAsInt()==1;
        for(int i=0,j=0;i<pixels.length;i++,j+=4) {
            int r = src[j+(bgra?2:0)]&255, g = src[j+1]&255, b = src[j+(bgra?0:2)]&255;
            pixels[i] = (src[j+3]<<24)|(r<<16)|(g<<8)|b;
        }
        return image;
    }

    boolean alive(){return process!=null&&process.isAlive();}
    void terminate() {
        if(process!=null && process.isAlive()) {
            process.descendants().forEach(ProcessHandle::destroyForcibly);
            process.destroyForcibly();
        }
    }

    @Override public void close() {
        if (process!=null) {
            try {
                output.write("{\"op\":\"close\"}\n".getBytes(StandardCharsets.UTF_8));
                output.close();
                if (!process.waitFor(2,TimeUnit.SECONDS)) {
                    terminate();
                    process.waitFor(2,TimeUnit.SECONDS);
                }
                input.close();
            } catch (InterruptedException ex) {
                terminate();
                Thread.currentThread().interrupt();
            } catch (IOException ex) {terminate();}
        }
        for(int attempt=0;attempt<4;attempt++) {
            boolean complete=true;
            try(var files=Files.walk(directory)) {
                for(Path file:files.sorted(Comparator.reverseOrder()).toList()) {
                    try {Files.deleteIfExists(file);} catch(IOException locked) {complete=false;}
                }
            } catch(IOException ignored) {complete=false;}
            if(complete||!Files.exists(directory))break;
            try { Thread.sleep(150); } catch(InterruptedException ex) {Thread.currentThread().interrupt();break;}
        }
    }
}
