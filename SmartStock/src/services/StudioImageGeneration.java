package services;

import com.google.gson.JsonObject;
import data.DB;
import data.EnvironmentProfile;
import utils.SecureFilePermissions;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Stream;

final class StudioImageGeneration implements AutoCloseable {
    static final String PATH = "/v1/studio/image-gen";
    static final String PERMISSION = "GENERATE_STUDIO_IMAGES";
    static final int MAX_BODY_BYTES = 16 * 1024 * 1024;
    private static final int REFERENCE_EDGE = 384;
    private static final int MAX_IMAGE_BYTES = 3 * 1024 * 1024;
    private static final int MAX_RESULT_BYTES = 5 * 1024 * 1024;
    private static final int MAX_PENDING = 8;
    private static final long GIB = 1024L * 1024 * 1024;
    private static final String QWEN_DIRECTORY = "qwen-image-edit-2511";
    private static final String QWEN_WEIGHTS = "qwen-image-edit-2511-Q2_K.gguf";
    private static final long MIN_FREE_DISK = 2L * 1024 * 1024 * 1024;
    private static final int MAX_SESSIONS = 100;
    private static final int MAX_TURNS = 100;
    private static final Logger LOG = Logger.getLogger(StudioImageGeneration.class.getName());
    private static final String JOB_COLUMNS = "j.id,j.prompt,j.shape,j.reference_count,j.status,j.message ";
    private final Path root;
    private final Path runtimeRoot;
    private final Connections connections;
    private final ProcessStart processStart;
    private final java.util.function.LongSupplier freeMemory;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "studio-image-gen");
        thread.setDaemon(true);
        return thread;
    });
    private boolean initialized;
    private boolean draining;
    private boolean closed;
    private UUID activeJob;
    private Process process;

    StudioImageGeneration() {
        this(EnvironmentProfile.active().file("studio-image-gen"), runtimeLocation(), DB::getConnection,
                ProcessBuilder::start, StudioMemory::availablePhysical);
    }

    StudioImageGeneration(Path root, Path runtimeRoot, Connections connections, ProcessStart processStart,
                          java.util.function.LongSupplier freeMemory) {
        this.root = root;
        this.runtimeRoot = runtimeRoot;
        this.connections = connections;
        this.processStart = processStart;
        this.freeMemory = freeMemory;
    }

    private static Path runtimeLocation() {
        String configured = System.getProperty("smartstock.imageGenRuntime", "").strip();
        if (!configured.isEmpty()) return Path.of(configured).toAbsolutePath().normalize();
        String localAppData = System.getenv("LOCALAPPDATA");
        return localAppData == null ? EnvironmentProfile.active().file("image-gen-runtime")
                : Path.of(localAppData, "SmartStudio-AI-Pilot");
    }

    synchronized Map<String, ?> execute(int location, int user, JsonObject body) throws Exception {
        if (closed) throw new Unavailable("Image Gen is shutting down.");
        try (Connection connection = connections.open()) {
            initialize(connection);
            return switch (string(body, "action", 16)) {
                case "LIST" -> Map.of("sessions", list(connection, location, user), "ready", runtimeReady(Model.FLUX),
                        "models", Stream.of(Model.values()).filter(this::runtimeReady).map(Model::name).toList());
                case "CREATE" -> create(connection, location, user);
                case "OPEN" -> Map.of("jobs", jobs(connection, ownSession(connection, location, user, id(body, "sessionId"))));
                case "RENAME" -> rename(connection, location, user, body);
                case "DELETE" -> delete(connection, location, user, body);
                case "SUBMIT" -> Map.of("job", submit(connection, location, user, body));
                case "STATUS" -> Map.of("job", ownJob(connection, location, user, id(body, "jobId")));
                case "CANCEL" -> Map.of("job", cancel(connection, location, user, id(body, "jobId")));
                case "IMAGE" -> image(connection, location, user, body);
                default -> throw new IllegalArgumentException("Unknown Image Gen action.");
            };
        }
    }

    private void initialize(Connection connection) throws Exception {
        if (initialized) return;
        Files.createDirectories(root);
        SecureFilePermissions.restrictDirectoryToOwner(root);
        update(connection, """
                UPDATE studio_image_gen_jobs SET status='FAILED', message='The store server restarted. Retry this request.'
                WHERE status IN ('QUEUED','RUNNING')
                """);
        try (Stream<Path> children = Files.list(root)) {
            for (Path child : children.toList()) {
                UUID jobId;
                try { jobId = UUID.fromString(child.getFileName().toString()); }
                catch (IllegalArgumentException ignored) { continue; }
                if (!folder(jobId).equals(child) || Files.isSymbolicLink(child)) continue;
                stopInterruptedProcess(child);
                if (count(connection, "SELECT count(*) FROM studio_image_gen_jobs WHERE id=?", jobId) == 0) {
                    removeFolder(child);
                } else {
                    Files.deleteIfExists(child.resolve("prompt.txt"));
                    if (count(connection, "SELECT count(*) FROM studio_image_gen_jobs WHERE id=? AND status='COMPLETE'", jobId) == 0)
                        Files.deleteIfExists(child.resolve("result.png"));
                }
            }
        }
        initialized = true;
    }

    private List<Session> list(Connection connection, int location, int user) throws SQLException {
        return query(connection, """
                SELECT id,title FROM studio_image_gen_sessions
                WHERE location_id=? AND user_id=? ORDER BY updated_at DESC,id
                """, row -> new Session(uuid(row, 1), row.getString(2)), location, user);
    }

    private Map<String, ?> create(Connection connection, int location, int user) throws SQLException {
        if (count(connection, "SELECT count(*) FROM studio_image_gen_sessions WHERE location_id=? AND user_id=?", location, user) >= MAX_SESSIONS)
            throw new IllegalArgumentException("Delete a saved session before creating another.");
        UUID id = UUID.randomUUID();
        String title = "New image session";
        update(connection, "INSERT INTO studio_image_gen_sessions(id,location_id,user_id,title) VALUES (?,?,?,?)",
                id, location, user, title);
        return Map.of("session", new Session(id, title));
    }

    private Map<String, ?> rename(Connection connection, int location, int user, JsonObject body) throws SQLException {
        UUID session = ownSession(connection, location, user, id(body, "sessionId"));
        update(connection, "UPDATE studio_image_gen_sessions SET title=?,updated_at=now() WHERE id=?",
                string(body, "title", 100), session);
        return Map.of("updated", true);
    }

    private Map<String, ?> delete(Connection connection, int location, int user, JsonObject body) throws SQLException {
        UUID session = ownSession(connection, location, user, id(body, "sessionId"));
        List<Job> jobs = jobs(connection, session);
        for (Job job : jobs) stopIfActive(job.id());
        update(connection, "DELETE FROM studio_image_gen_sessions WHERE id=?", session);
        for (Job job : jobs) if (!job.id().equals(activeJob)) removeFolder(folder(job.id()));
        return Map.of("deleted", true);
    }

    private UUID ownSession(Connection connection, int location, int user, UUID session) throws SQLException {
        if (count(connection, "SELECT count(*) FROM studio_image_gen_sessions WHERE id=? AND location_id=? AND user_id=?",
                session, location, user) == 0) throw new Missing();
        return session;
    }

    private List<Job> jobs(Connection connection, UUID session) throws SQLException {
        return query(connection, "SELECT " + JOB_COLUMNS + """
                FROM studio_image_gen_jobs j WHERE j.session_id=? ORDER BY j.created_at,j.id
                """, this::job, session);
    }

    private Job ownJob(Connection connection, int location, int user, UUID id) throws SQLException {
        List<Job> records = query(connection, "SELECT " + JOB_COLUMNS + """
                FROM studio_image_gen_jobs j JOIN studio_image_gen_sessions s ON j.session_id=s.id
                WHERE j.id=? AND s.location_id=? AND s.user_id=?
                """, this::job, id, location, user);
        if (records.isEmpty()) throw new Missing();
        return records.get(0);
    }

    private Job submit(Connection connection, int location, int user, JsonObject body) throws Exception {
        UUID session = ownSession(connection, location, user, id(body, "sessionId"));
        UUID request = id(body, "jobId");
        if (count(connection, "SELECT count(*) FROM studio_image_gen_jobs WHERE id=? AND session_id=?", request, session) > 0)
            return ownJob(connection, location, user, request);
        Model model = body.has("model") ? Model.parse(string(body, "model", 16)) : Model.FLUX;
        if (!runtimeReady(model)) throw new Unavailable("The selected image model is unavailable on the store server.");
        if (Files.getFileStore(root).getUsableSpace() < MIN_FREE_DISK)
            throw new Unavailable("Image Gen is out of storage space on the store server.");
        if (count(connection, "SELECT count(*) FROM studio_image_gen_jobs WHERE status IN ('QUEUED','RUNNING')") >= MAX_PENDING)
            throw new Unavailable("The image queue is full. Try again after a job finishes.");
        if (count(connection, "SELECT count(*) FROM studio_image_gen_jobs WHERE session_id=?", session) >= MAX_TURNS)
            throw new IllegalArgumentException("Start a new session to generate more images.");
        String prompt = string(body, "prompt", 4000);
        if (prompt.contains("<lora:")) throw new IllegalArgumentException("Model adapter tags are managed by the store server.");
        Shape shape;
        try { shape = Shape.valueOf(string(body, "shape", 12)); }
        catch (IllegalArgumentException ex) { throw new IllegalArgumentException("Choose a supported image shape."); }
        List<byte[]> refs = references(body);
        if (model == Model.QWEN && refs.isEmpty()) throw new IllegalArgumentException("Add a reference photo for Qwen Image Edit.");
        if (count(connection, "SELECT count(*) FROM studio_image_gen_jobs WHERE id=?", request) > 0) throw new Missing();
        Path dir = folder(request);
        if (Files.exists(dir)) removeFolder(dir);
        Files.createDirectory(dir);
        try {
            SecureFilePermissions.restrictDirectoryToOwner(dir);
            if (model == Model.QWEN) Files.createFile(dir.resolve("qwen-model"));
            for (int index = 0; index < refs.size(); index++)
                Files.write(reference(dir, index + 1), refs.get(index));
            connection.setAutoCommit(false);
            try {
                update(connection, """
                        INSERT INTO studio_image_gen_jobs(id,session_id,prompt,shape,reference_count,status)
                        VALUES (?,?,?,?,?,'QUEUED')
                        """, request, session, prompt, shape.name(), refs.size());
                update(connection, """
                        UPDATE studio_image_gen_sessions SET updated_at=now(),
                        title=CASE WHEN title='New image session' THEN ? ELSE title END WHERE id=?
                        """, shortTitle(prompt), session);
                connection.commit();
            } catch (SQLException ex) {
                connection.rollback();
                throw ex;
            } finally {
                connection.setAutoCommit(true);
            }
        } catch (Exception ex) {
            // A failed commit acknowledgement can be ambiguous. Preserve the files
            // until recovery can look up the job against a fresh connection.
            if (!(ex instanceof SQLException)) removeFolder(dir);
            throw ex;
        }
        schedule();
        return ownJob(connection, location, user, request);
    }

    private Job cancel(Connection connection, int location, int user, UUID id) throws SQLException {
        ownJob(connection, location, user, id);
        update(connection, "UPDATE studio_image_gen_jobs SET status='CANCELED' WHERE id=? AND status IN ('QUEUED','RUNNING')", id);
        stopIfActive(id);
        return ownJob(connection, location, user, id);
    }

    private Map<String, ?> image(Connection connection, int location, int user, JsonObject body) throws Exception {
        Job job = ownJob(connection, location, user, id(body, "jobId"));
        int index;
        try {
            index = body.get("index").getAsBigDecimal().intValueExact();
        } catch (RuntimeException ex) {
            throw new IllegalArgumentException("Choose a valid image.");
        }
        if (index < 0 || index > job.referenceCount() || index == 0 && !"COMPLETE".equals(job.status())) throw new Missing();
        Path dir = folder(job.id());
        Path path = index == 0 ? dir.resolve("result.png") : reference(dir, index);
        if (!Files.isRegularFile(path) || Files.size(path) > MAX_RESULT_BYTES) throw new Missing();
        return Map.of("png", Base64.getEncoder().encodeToString(Files.readAllBytes(path)));
    }

    private void schedule() {
        if (!draining && !closed) {
            draining = true;
            worker.execute(this::drain);
        }
    }

    private void drain() {
        try {
            while (true) {
                Job job;
                synchronized (this) {
                    if (closed) {
                        draining = false;
                        return;
                    }
                    try (Connection connection = connections.open()) {
                        List<Job> pending = query(connection, "SELECT " + JOB_COLUMNS + """
                            FROM studio_image_gen_jobs j WHERE j.status='QUEUED' ORDER BY j.created_at,j.id LIMIT 1
                            """, this::job);
                        if (pending.isEmpty()) {
                            draining = false;
                            return;
                        }
                        job = pending.get(0);
                        update(connection, "UPDATE studio_image_gen_jobs SET status='RUNNING' WHERE id=?", job.id());
                        activeJob = job.id();
                    }
                }
                render(job);
            }
        } catch (Exception ex) {
            LOG.log(Level.WARNING, "The Studio image generation queue stopped.", ex);
            synchronized (this) {
                stopIfActive(activeJob);
                activeJob = null;
                process = null;
                draining = false;
                initialized = false;
            }
        }
    }

    private void render(Job job) throws SQLException {
        Path dir = folder(job.id());
        Path output = dir.resolve("result.png");
        boolean success = false;
        String message = "The image could not be generated. Try again.";
        try {
            Path prompt;
            synchronized (this) {
                if (closed || !running(job.id())) return;
                if (!runtimeReady(job.model())) {
                    message = "The image model is unavailable on the store server.";
                    return;
                }
                if (freeMemory.getAsLong() < job.model().minimumFreeGiB * GIB) {
                    message = "The store server is low on memory. Try again shortly.";
                    return;
                }
                prompt = Files.writeString(dir.resolve("prompt.txt"), job.prompt());
            }
            long deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(8);
            int seed = ThreadLocalRandom.current().nextInt(Integer.MAX_VALUE - 1);
            RenderResult result = renderAttempt(job, dir, prompt, output, deadline, seed);
            if (result == RenderResult.BLANK) {
                result = renderAttempt(job, dir, prompt, output, deadline, seed + 1);
            }
            success = result == RenderResult.COMPLETE;
            message = switch (result) {
                case BLANK -> "The model returned blank images. Try a different prompt or different reference photos.";
                case TIMED_OUT -> "Image generation timed out. Try again.";
                case LOW_MEMORY -> "Image generation stopped because the store server is low on memory.";
                default -> message;
            };
        } catch (Exception ex) {
            LOG.log(Level.WARNING, "Studio image inference failed for job " + job.id(), ex);
            if (ex instanceof InterruptedException) Thread.currentThread().interrupt();
        } finally {
            synchronized (this) {
                stopIfActive(job.id());
                try (Connection connection = connections.open()) {
                    int changed = update(connection, """
                            UPDATE studio_image_gen_jobs SET status=?,message=? WHERE id=? AND status='RUNNING'
                            """, success ? "COMPLETE" : "FAILED", success ? "" : message, job.id());
                    if (count(connection, "SELECT count(*) FROM studio_image_gen_jobs WHERE id=?", job.id()) == 0) removeFolder(dir);
                    else {
                        Files.deleteIfExists(dir.resolve("prompt.txt"));
                        Files.deleteIfExists(dir.resolve("process.txt"));
                        if (!success || changed == 0) Files.deleteIfExists(output);
                    }
                } catch (IOException ex) {
                    LOG.log(Level.WARNING, "Could not clean up Studio image job " + job.id(), ex);
                } finally {
                    process = null;
                    activeJob = null;
                }
            }
        }
    }

    private RenderResult renderAttempt(Job job, Path dir, Path prompt, Path output, long deadline, int seed)
            throws IOException, SQLException, InterruptedException {
        Process child;
        synchronized (this) {
            if (closed || !running(job.id())) return RenderResult.FAILED;
            if (deadline - System.nanoTime() <= 0) return RenderResult.TIMED_OUT;
            Files.deleteIfExists(output);
            ProcessBuilder builder = new ProcessBuilder(command(job, dir, prompt, output, seed))
                    .directory(runtimeRoot.resolve("runtime").toFile())
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD);
            process = child = processStart.start(builder);
            recordProcess(dir, child);
        }
        RenderResult stopped = waitForRender(child, job.model(), deadline);
        if (stopped != null) return stopped;
        if (child.exitValue() != 0 || !Files.isRegularFile(output) || Files.size(output) > MAX_RESULT_BYTES)
            return RenderResult.FAILED;
        BufferedImage generated = ImageIO.read(output.toFile());
        Shape shape = Shape.valueOf(job.shape());
        if (generated == null || generated.getWidth() != shape.width(job.referenceCount())
                || generated.getHeight() != shape.height(job.referenceCount())) return RenderResult.FAILED;
        return isBlank(generated) ? RenderResult.BLANK : RenderResult.COMPLETE;
    }

    private RenderResult waitForRender(Process child, Model model, long deadline) throws InterruptedException {
        long remaining = Math.max(0, deadline - System.nanoTime());
        long interval = model == Model.QWEN ? TimeUnit.SECONDS.toNanos(1) : remaining;
        while (!child.waitFor(Math.min(interval, remaining), TimeUnit.NANOSECONDS)) {
            remaining = deadline - System.nanoTime();
            if (remaining <= 0) {
                child.destroyForcibly().waitFor();
                return RenderResult.TIMED_OUT;
            }
            if (model == Model.QWEN && freeMemory.getAsLong() < 3 * GIB) {
                child.destroyForcibly().waitFor();
                return RenderResult.LOW_MEMORY;
            }
        }
        return null;
    }

    static boolean isBlank(BufferedImage image) {
        boolean white = true;
        boolean black = true;
        int[] row = new int[image.getWidth()];
        for (int y = 0; y < image.getHeight(); y++) {
            image.getRGB(0, y, row.length, 1, row, 0, row.length);
            for (int pixel : row) {
                int alpha = pixel >>> 24;
                int red = pixel >>> 16 & 255;
                int green = pixel >>> 8 & 255;
                int blue = pixel & 255;
                // Match the Studio preview, which composites transparency over white.
                white &= (255 - Math.min(red, Math.min(green, blue))) * alpha <= 3 * 255;
                black &= (255 - Math.max(red, Math.max(green, blue))) * alpha >= 252 * 255;
                if (!white && !black) return false;
            }
        }
        return true;
    }

    private enum RenderResult { COMPLETE, BLANK, FAILED, TIMED_OUT, LOW_MEMORY }

    private boolean running(UUID id) throws SQLException {
        try (Connection connection = connections.open()) {
            return count(connection, "SELECT count(*) FROM studio_image_gen_jobs WHERE id=? AND status='RUNNING'", id) > 0;
        }
    }

    private List<String> command(Job job, Path dir, Path prompt, Path output, int seed) {
        Shape shape = Shape.valueOf(job.shape());
        var args = new ArrayList<>(List.of(runtimeRoot.resolve("runtime/sd-cli.exe").toString(),
                "--prompt-file", prompt.toString(), "-W", Integer.toString(shape.width(job.referenceCount())),
                "-H", Integer.toString(shape.height(job.referenceCount())),
                "--sampling-method", "euler", "-s", Integer.toString(seed), "-o", output.toString()));
        if (job.model() == Model.QWEN) {
            Path qwen = runtimeRoot.resolve(QWEN_DIRECTORY);
            args.addAll(List.of("--diffusion-model", qwen.resolve(QWEN_WEIGHTS).toString(),
                    "--llm", qwen.resolve("Qwen2.5-VL-7B-Instruct.Q4_K_S.gguf").toString(),
                    "--llm_vision", qwen.resolve("Qwen2.5-VL-7B-Instruct.mmproj-Q8_0.gguf").toString(),
                    "--vae", qwen.resolve("qwen_image_vae.safetensors").toString(),
                    "--steps", "6", "--cfg-scale", "2.5",
                    "--model-args", "qwen_image_zero_cond_t=true", "--flow-shift", "3", "--threads", "4",
                    "--backend", "Vulkan0", "--auto-fit", "off", "--params-backend", "disk",
                    "--max-vram", "Vulkan0=2", "--mmap", "--vae-tiling", "--disable-prefetch", "--flash-attn", "on"));
        } else {
            args.addAll(List.of("--steps", "4", "--cfg-scale", "1",
                    "--diffusion-model", runtimeRoot.resolve("flux-2-klein-4b-Q4_0.gguf").toString(),
                    "--llm", runtimeRoot.resolve("Qwen3-4B-Q4_K_M.gguf").toString(),
                    "--vae", runtimeRoot.resolve("flux2-vae.safetensors").toString()));
        }
        for (int index = 1; index <= job.referenceCount(); index++) {
            args.add("--ref-image");
            args.add(reference(dir, index).toString());
        }
        return args;
    }

    private boolean runtimeReady(Model model) {
        if (!readable(runtimeRoot.resolve("runtime/sd-cli.exe"))) return false;
        if (model == Model.FLUX) {
            return Stream.of("flux-2-klein-4b-Q4_0.gguf", "Qwen3-4B-Q4_K_M.gguf", "flux2-vae.safetensors")
                    .map(runtimeRoot::resolve).allMatch(StudioImageGeneration::readable);
        }
        Path qwen = runtimeRoot.resolve(QWEN_DIRECTORY);
        return Stream.of("benchmark-passed", "verified-assets.json", "verified-q2.json", QWEN_WEIGHTS,
                        "Qwen2.5-VL-7B-Instruct.Q4_K_S.gguf", "Qwen2.5-VL-7B-Instruct.mmproj-Q8_0.gguf",
                        "qwen_image_vae.safetensors")
                .map(qwen::resolve).allMatch(StudioImageGeneration::readable);
    }

    private static boolean readable(Path path) {
        return Files.isRegularFile(path) && Files.isReadable(path);
    }

    private static void recordProcess(Path dir, Process child) throws IOException {
        long pid = child.pid();
        if (pid <= 0) return;
        var started = child.info().startInstant();
        if (started.isPresent()) Files.writeString(dir.resolve("process.txt"), pid + "\n" + started.get());
    }

    private static void stopInterruptedProcess(Path dir) throws Exception {
        Path record = dir.resolve("process.txt");
        if (!Files.isRegularFile(record)) return;
        List<String> identity = Files.readAllLines(record);
        if (identity.size() == 2) {
            try {
                var pid = ProcessHandle.of(Long.parseLong(identity.get(0)));
                var started = java.time.Instant.parse(identity.get(1));
                if (pid.isPresent() && pid.get().info().startInstant().filter(started::equals).isPresent()) {
                    ProcessHandle oldProcess = pid.get();
                    oldProcess.destroyForcibly();
                    oldProcess.onExit().get(5, TimeUnit.SECONDS);
                }
            } catch (IllegalArgumentException | java.time.format.DateTimeParseException ex) {
                LOG.fine("Ignored an invalid interrupted Image Gen process record.");
            }
        }
        Files.deleteIfExists(record);
    }

    private void stopIfActive(UUID job) {
        if (job != null && job.equals(activeJob) && process != null && process.isAlive()) process.destroyForcibly();
    }

    @Override public void close() {
        synchronized (this) {
            closed = true;
            stopIfActive(activeJob);
            worker.shutdown();
        }
        try {
            if (!worker.awaitTermination(3, TimeUnit.SECONDS)) worker.shutdownNow();
        } catch (InterruptedException ex) {
            worker.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    private Path folder(UUID id) {
        return root.resolve(id.toString());
    }

    private static Path reference(Path dir, int index) {
        return dir.resolve("reference-" + index + ".png");
    }

    private static void removeFolder(Path dir) {
        try {
            if (Files.isDirectory(dir) && !Files.isSymbolicLink(dir)) {
                try (Stream<Path> entries = Files.list(dir)) {
                    for (Path entry : entries.toList()) Files.deleteIfExists(entry);
                }
            }
            Files.deleteIfExists(dir);
        } catch (IOException ex) {
            LOG.log(Level.WARNING, "Could not remove an Image Gen folder. Startup will retry cleanup.", ex);
        }
    }

    private static List<byte[]> references(JsonObject body) throws IOException {
        if (!body.has("references")) return List.of();
        if (!body.get("references").isJsonArray() || body.getAsJsonArray("references").size() > 3)
            throw new IllegalArgumentException("Attach up to three reference images.");
        var refs = new ArrayList<byte[]>();
        for (var value : body.getAsJsonArray("references")) {
            if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString() ||
                    value.getAsString().length() > MAX_IMAGE_BYTES * 4 / 3)
                throw new IllegalArgumentException("Each reference must be a PNG or JPEG up to 3 MB.");
            byte[] bytes = Base64.getDecoder().decode(value.getAsString());
            refs.add(normalize(bytes));
        }
        return refs;
    }

    static byte[] normalize(byte[] bytes) throws IOException {
        try (var input = new javax.imageio.stream.MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) throw new IllegalArgumentException("Attach a readable PNG or JPEG image.");
            var reader = readers.next();
            try {
                reader.setInput(input, true, true);
                String format = reader.getFormatName();
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                if ((!format.equalsIgnoreCase("PNG") && !format.equalsIgnoreCase("JPEG")) ||
                        width < 32 || height < 32 || (long) width * height > 25_000_000L)
                    throw new IllegalArgumentException("References must be PNG or JPEG, at least 32 pixels per side and up to 25 megapixels.");
                double scale = Math.min(1, (double) REFERENCE_EDGE / Math.max(width, height));
                BufferedImage normalized = new BufferedImage(Math.max(1, (int) Math.round(width * scale)),
                        Math.max(1, (int) Math.round(height * scale)), BufferedImage.TYPE_INT_RGB);
                var graphics = normalized.createGraphics();
                try {
                    graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
                    var read = reader.getDefaultReadParam();
                    int sample = Math.max(1, Math.max(width, height) / REFERENCE_EDGE);
                    read.setSourceSubsampling(sample, sample, 0, 0);
                    graphics.drawImage(reader.read(0, read), 0, 0, normalized.getWidth(), normalized.getHeight(), Color.WHITE, null);
                } finally {
                    graphics.dispose();
                }
                var output = new java.io.ByteArrayOutputStream();
                ImageIO.write(normalized, "PNG", output);
                return output.toByteArray();
            } catch (javax.imageio.IIOException ex) {
                throw new IllegalArgumentException("The reference image could not be read.");
            } finally {
                reader.dispose();
            }
        }
    }

    private static String shortTitle(String prompt) {
        String line = prompt.replaceAll("\\s+", " ");
        return line.length() <= 80 ? line : line.substring(0, line.offsetByCodePoints(0, Math.min(79, line.codePointCount(0, line.length())))) + "…";
    }

    private static String string(JsonObject body, String key, int limit) {
        var value = body.get(key);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString())
            throw new IllegalArgumentException("Enter a valid " + key + ".");
        String text = value.getAsString().strip();
        if (text.isEmpty() || text.length() > limit || text.indexOf(0) >= 0)
            throw new IllegalArgumentException("Enter a " + key + " between 1 and " + limit + " characters.");
        return text;
    }

    private static UUID id(JsonObject body, String key) {
        return UUID.fromString(string(body, key, 36));
    }

    private static UUID uuid(ResultSet row, int column) throws SQLException {
        return row.getObject(column, UUID.class);
    }

    private Job job(ResultSet row) throws SQLException {
        UUID id = uuid(row, 1);
        Model model = Files.isRegularFile(folder(id).resolve("qwen-model")) ? Model.QWEN : Model.FLUX;
        return new Job(id, row.getString(2), row.getString(3), row.getInt(4), row.getString(5), row.getString(6), model);
    }

    private static int count(Connection connection, String sql, Object... args) throws SQLException {
        return query(connection, sql, row -> row.getInt(1), args).get(0);
    }

    private static int update(Connection connection, String sql, Object... args) throws SQLException {
        try (var statement = connection.prepareStatement(sql)) {
            for (int index = 0; index < args.length; index++) statement.setObject(index + 1, args[index]);
            return statement.executeUpdate();
        }
    }

    private static <T> List<T> query(Connection connection, String sql, ReadRow<T> reader, Object... args) throws SQLException {
        try (var statement = connection.prepareStatement(sql)) {
            for (int index = 0; index < args.length; index++) statement.setObject(index + 1, args[index]);
            try (var rows = statement.executeQuery()) {
                var result = new ArrayList<T>();
                while (rows.next()) result.add(reader.read(rows));
                return result;
            }
        }
    }

    interface Connections { Connection open() throws SQLException; }
    interface ProcessStart { Process start(ProcessBuilder command) throws IOException; }
    private interface ReadRow<T> { T read(ResultSet row) throws SQLException; }
    private record Session(UUID id, String title) {}
    private record Job(UUID id, String prompt, String shape, int referenceCount, String status, String message, Model model) {}

    private enum Model {
        FLUX(12), QWEN(12);
        private final int minimumFreeGiB;
        Model(int minimumFreeGiB) { this.minimumFreeGiB = minimumFreeGiB; }

        static Model parse(String value) {
            try { return valueOf(value); }
            catch (IllegalArgumentException ex) { throw new IllegalArgumentException("Choose a supported image model."); }
        }
    }
    private enum Shape {
        SQUARE(1024, 1024), PORTRAIT(768, 1024), LANDSCAPE(1024, 768);
        private final int width;
        private final int height;
        Shape(int width, int height) { this.width = width; this.height = height; }

        int width(int referenceCount) { return referenceCount == 0 ? width : width / 2; }
        int height(int referenceCount) { return referenceCount == 0 ? height : height / 2; }
    }

    static final class Missing extends RuntimeException {}
    static final class Unavailable extends RuntimeException {
        Unavailable(String message) { super(message); }
    }
}
