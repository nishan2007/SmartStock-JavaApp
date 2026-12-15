package services;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class StudioImageGenerationTest {
    private static final String TEST_DB = "jdbc:postgresql://127.0.0.1:55461/smartstock_image_gen_test";
    private static final Gson JSON = new Gson();

    @Test void normalizesPhotoInputAndRejectsInvalidImages() throws Exception {
        byte[] normalized = StudioImageGeneration.normalize(png(1536, 768));
        BufferedImage result = ImageIO.read(new ByteArrayInputStream(normalized));
        assertEquals(384, result.getWidth());
        assertEquals(192, result.getHeight());
        assertFalse(result.getColorModel().hasAlpha());
        assertThrows(IllegalArgumentException.class, () -> StudioImageGeneration.normalize(new byte[]{1, 2, 3}));
        byte[] smallImage = png(20, 200);
        assertThrows(IllegalArgumentException.class, () -> StudioImageGeneration.normalize(smallImage));
    }

    @Test void distinguishesBlankOutputsFromVisibleArtwork() {
        var image = new BufferedImage(32, 32, BufferedImage.TYPE_INT_ARGB);
        assertTrue(StudioImageGeneration.isBlank(image));
        var graphics = image.createGraphics();
        try {
            for (var color : java.util.List.of(java.awt.Color.WHITE, java.awt.Color.BLACK, new java.awt.Color(253, 254, 255))) {
                graphics.setColor(color);
                graphics.fillRect(0, 0, image.getWidth(), image.getHeight());
                assertTrue(StudioImageGeneration.isBlank(image));
            }
        } finally {
            graphics.dispose();
        }
        image.setRGB(7, 8, java.awt.Color.RED.getRGB());
        assertFalse(StudioImageGeneration.isBlank(image));
    }

    @Test void privateHistoryQueueCancellationAndRecovery(@TempDir Path temp) throws Exception {
        String configured = System.getProperty("smartstock.imageGen.test.jdbc", "");
        assumeTrue(!configured.isBlank(), "Requires an isolated local PostgreSQL instance.");
        assertEquals(TEST_DB, configured);
        createSchema();
        Path runtime = Files.createDirectory(temp.resolve("runtime-home"));
        Files.createDirectory(runtime.resolve("runtime"));
        for (String name : new String[]{"runtime/sd-cli.exe", "flux-2-klein-4b-Q4_0.gguf",
                "Qwen3-4B-Q4_K_M.gguf", "flux2-vae.safetensors"}) Files.createFile(runtime.resolve(name));
        Path storage = temp.resolve("profile-images");
        BlockingQueue<TestProcess> launched = new LinkedBlockingQueue<>();
        var availableMemory = new java.util.concurrent.atomic.AtomicLong(Long.MAX_VALUE);
        StudioImageGeneration.ProcessStart start = builder -> {
            TestProcess process = new TestProcess(builder);
            launched.add(process);
            return process;
        };

        String session;
        UUID first = UUID.randomUUID();
        try (var service = new StudioImageGeneration(storage, runtime, StudioImageGenerationTest::open, start, availableMemory::get)) {
            session = call(service, 1, 10, request("CREATE")).getAsJsonObject("session").get("id").getAsString();
            assertEquals(1, call(service, 1, 10, request("LIST")).getAsJsonArray("sessions").size());
            assertEquals(0, call(service, 1, 11, request("LIST")).getAsJsonArray("sessions").size());
            assertEquals(0, call(service, 2, 10, request("LIST")).getAsJsonArray("sessions").size());
            assertThrows(StudioImageGeneration.Missing.class,
                    () -> call(service, 2, 10, session("OPEN", session)));
            assertThrows(StudioImageGeneration.Missing.class,
                    () -> call(service, 1, 11, session("RENAME", session)));

            JsonObject submission = submission(session, first);
            JsonArray photos = new JsonArray();
            photos.add(Base64.getEncoder().encodeToString(png(128, 128)));
            photos.add(Base64.getEncoder().encodeToString(png(128, 128)));
            photos.add(Base64.getEncoder().encodeToString(png(128, 128)));
            submission.add("references", photos);
            call(service, 1, 10, submission);
            TestProcess active = launched.poll(5, TimeUnit.SECONDS);
            assertNotNull(active);
            assertEquals(3, active.builder.command().stream().filter("--ref-image"::equals).count());
            assertEquals(512, active.width());
            assertEquals("RUNNING", status(call(service, 1, 10, submission)));
            assertEquals(1, call(service, 1, 10, session("OPEN", session)).getAsJsonArray("jobs").size());

            UUID queued = UUID.randomUUID();
            assertEquals("QUEUED", status(call(service, 1, 10, submission(session, queued))));
            assertEquals("CANCELED", status(call(service, 1, 10, job("CANCEL", queued))));
            assertThrows(StudioImageGeneration.Missing.class, () -> call(service, 1, 11, job("STATUS", first)));

            active.completeImage(true);
            TestProcess retry = launched.poll(5, TimeUnit.SECONDS);
            assertNotNull(retry);
            assertNotEquals(active.option("-s"), retry.option("-s"));
            assertEquals(active.option("-o"), retry.option("-o"));
            assertEquals("RUNNING", status(call(service, 1, 10, job("STATUS", first))));
            retry.completeImage(false);
            awaitStatus(service, first, "COMPLETE");
            JsonObject original = job("IMAGE", first);
            original.addProperty("index", 0);
            assertTrue(call(service, 1, 10, original).get("png").getAsString().length() > 100);
            assertThrows(StudioImageGeneration.Missing.class, () -> call(service, 2, 10, original));
            original.addProperty("index", 2);
            assertTrue(call(service, 1, 10, original).has("png"));
            assertNull(launched.poll(200, TimeUnit.MILLISECONDS));

            UUID canceled = UUID.randomUUID();
            call(service, 1, 10, submission(session, canceled));
            TestProcess running = launched.poll(5, TimeUnit.SECONDS);
            assertNotNull(running);
            assertEquals(1024, running.width());
            assertEquals("CANCELED", status(call(service, 1, 10, job("CANCEL", canceled))));
            assertTrue(running.waitFor(5, TimeUnit.SECONDS));

            UUID blank = UUID.randomUUID();
            call(service, 1, 10, submission(session, blank));
            for (int attempt = 0; attempt < 2; attempt++) {
                TestProcess renderer = launched.poll(5, TimeUnit.SECONDS);
                assertNotNull(renderer);
                renderer.completeImage(true);
            }
            awaitStatus(service, blank, "FAILED");
            JsonObject blankStatus = call(service, 1, 10, job("STATUS", blank)).getAsJsonObject("job");
            assertTrue(blankStatus.get("message").getAsString().contains("blank"));
            JsonObject missing = job("IMAGE", blank);
            missing.addProperty("index", 0);
            assertThrows(StudioImageGeneration.Missing.class, () -> call(service, 1, 10, missing));
            assertNull(launched.poll(200, TimeUnit.MILLISECONDS));

            Path qwen = Files.createDirectory(runtime.resolve("qwen-image-edit-2511"));
            for (String asset : java.util.List.of("verified-assets.json", "verified-q2.json", "qwen-image-edit-2511-Q2_K.gguf",
                    "Qwen2.5-VL-7B-Instruct.Q4_K_S.gguf", "Qwen2.5-VL-7B-Instruct.mmproj-Q8_0.gguf",
                    "qwen_image_vae.safetensors"))
                Files.createFile(qwen.resolve(asset));
            JsonObject edit = submission(session, UUID.randomUUID());
            edit.addProperty("model", "QWEN");
            assertThrows(StudioImageGeneration.Unavailable.class, () -> call(service, 1, 10, edit));
            Files.createFile(qwen.resolve("benchmark-passed"));
            assertTrue(call(service, 1, 10, request("LIST")).getAsJsonArray("models")
                    .contains(new com.google.gson.JsonPrimitive("QWEN")));
            assertThrows(IllegalArgumentException.class, () -> call(service, 1, 10, edit));
            edit.add("references", photos);
            UUID editId = UUID.fromString(edit.get("jobId").getAsString());
            call(service, 1, 10, edit);
            TestProcess qwenProcess = launched.poll(5, TimeUnit.SECONDS);
            assertNotNull(qwenProcess);
            assertTrue(qwenProcess.option("--diffusion-model").endsWith("qwen-image-edit-2511-Q2_K.gguf"));
            assertEquals("qwen_image_zero_cond_t=true", qwenProcess.option("--model-args"));
            assertEquals("disk", qwenProcess.option("--params-backend"));
            assertEquals("6", qwenProcess.option("--steps"));
            assertEquals(edit.get("prompt").getAsString(), Files.readString(Path.of(qwenProcess.option("--prompt-file"))));
            qwenProcess.completeImage(false);
            awaitStatus(service, editId, "COMPLETE");
            assertEquals("QWEN", call(service, 1, 10, job("STATUS", editId))
                    .getAsJsonObject("job").get("model").getAsString());

            UUID memoryJob = UUID.randomUUID();
            edit.addProperty("jobId", memoryJob.toString());
            call(service, 1, 10, edit);
            TestProcess lowMemory = launched.poll(5, TimeUnit.SECONDS);
            assertNotNull(lowMemory);
            availableMemory.set(2L * 1024 * 1024 * 1024);
            awaitStatus(service, memoryJob, "FAILED");
            assertTrue(lowMemory.waitFor(1, TimeUnit.SECONDS));
            String failure = call(service, 1, 10, job("STATUS", memoryJob))
                    .getAsJsonObject("job").get("message").getAsString();
            assertTrue(failure.contains("low on memory"));
        }

        UUID interrupted = UUID.randomUUID();
        try (Connection c = open(); var statement = c.prepareStatement("""
                INSERT INTO studio_image_gen_jobs(id,session_id,prompt,shape,reference_count,status)
                VALUES (?,?,'Interrupted render','SQUARE',0,'RUNNING')
                """)) {
            statement.setObject(1, interrupted);
            statement.setObject(2, UUID.fromString(session));
            statement.executeUpdate();
        }
        try (var restarted = new StudioImageGeneration(storage, runtime, StudioImageGenerationTest::open, start, () -> Long.MAX_VALUE)) {
            assertEquals("FAILED", status(call(restarted, 1, 10, job("STATUS", interrupted))));
            assertEquals("COMPLETE", status(call(restarted, 1, 10, job("STATUS", first))));
            assertTrue(call(restarted, 1, 10, session("DELETE", session)).get("deleted").getAsBoolean());
            assertFalse(Files.exists(storage.resolve(first.toString())));
            assertThrows(StudioImageGeneration.Missing.class, () -> call(restarted, 1, 10, job("STATUS", first)));
        }
    }

    private static void createSchema() throws Exception {
        try (Connection c = open(); var setup = c.createStatement()) {
            setup.execute("""
                    CREATE TABLE roles(role_id integer PRIMARY KEY, role_name text);
                    CREATE TABLE permissions(permission_id serial PRIMARY KEY, permission_key text UNIQUE, permission_name text,
                        description text, permission_group text, permission_subgroup text);
                    CREATE TABLE role_permissions(role_id integer,permission_id integer,updated_at timestamptz,
                        PRIMARY KEY(role_id,permission_id));
                    INSERT INTO roles VALUES (1,'ADMIN'),(2,'Studio');
                    """);
            String migration = "database/migrations/v1_after/20261209140000_studio_image_gen.sql";
            SqlScriptRunner.runResource(c, migration);
            SqlScriptRunner.runResource(c, migration);
            SqlScriptRunner.runResource(c, "database/migrations/v1_after/20261209140100_studio_image_gen_permission_cloud.sql");
            try (var grants = setup.executeQuery("""
                    SELECT rp.role_id FROM role_permissions rp JOIN permissions p USING(permission_id)
                    WHERE p.permission_key='GENERATE_STUDIO_IMAGES'
                    """)) {
                assertTrue(grants.next());
                assertEquals(1, grants.getInt(1));
                assertFalse(grants.next());
            }
        }
    }

    private static Connection open() throws SQLException {
        return DriverManager.getConnection(TEST_DB, "image_gen_test", "");
    }

    private static JsonObject call(StudioImageGeneration service, int location, int user, JsonObject body) throws Exception {
        Map<String, ?> result = service.execute(location, user, body);
        return JSON.toJsonTree(result).getAsJsonObject();
    }

    private static JsonObject request(String action) {
        var body = new JsonObject();
        body.addProperty("action", action);
        return body;
    }

    private static JsonObject session(String action, String session) {
        JsonObject body = request(action);
        body.addProperty("sessionId", session);
        return body;
    }

    private static JsonObject job(String action, UUID id) {
        JsonObject body = request(action);
        body.addProperty("jobId", id.toString());
        return body;
    }

    private static JsonObject submission(String session, UUID id) {
        JsonObject body = job("SUBMIT", id);
        body.addProperty("sessionId", session);
        body.addProperty("prompt", "Arrange two shapes.");
        body.addProperty("shape", "SQUARE");
        return body;
    }

    private static String status(JsonObject data) {
        return data.getAsJsonObject("job").get("status").getAsString();
    }

    private static void awaitStatus(StudioImageGeneration service, UUID id, String expected) throws Exception {
        String current = "";
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            current = status(call(service, 1, 10, job("STATUS", id)));
            if (current.equals(expected)) return;
            Thread.sleep(40);
        }
        assertEquals(expected, current);
    }

    private static byte[] png(int width, int height) throws Exception {
        var bytes = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB), "PNG", bytes));
        return bytes.toByteArray();
    }

    private static final class TestProcess extends Process {
        final ProcessBuilder builder;
        final CountDownLatch finished = new CountDownLatch(1);
        volatile int exit = 1;

        TestProcess(ProcessBuilder builder) { this.builder = builder; }

        String option(String name) {
            var args = builder.command();
            return args.get(args.indexOf(name) + 1);
        }

        int width() { return Integer.parseInt(option("-W")); }

        void completeImage(boolean blank) throws IOException {
            var output = Path.of(option("-o"));
            var image = new BufferedImage(width(), Integer.parseInt(option("-H")), BufferedImage.TYPE_INT_RGB);
            if (!blank) image.setRGB(width() / 2, image.getHeight() / 2, java.awt.Color.RED.getRGB());
            assertTrue(ImageIO.write(image, "PNG", output.toFile()));
            exit = 0;
            finished.countDown();
        }

        @Override public OutputStream getOutputStream() { return OutputStream.nullOutputStream(); }
        @Override public InputStream getInputStream() { return InputStream.nullInputStream(); }
        @Override public InputStream getErrorStream() { return InputStream.nullInputStream(); }
        @Override public int waitFor() throws InterruptedException { finished.await(); return exit; }
        @Override public boolean waitFor(long timeout, TimeUnit unit) throws InterruptedException { return finished.await(timeout, unit); }
        @Override public int exitValue() {
            if (finished.getCount() > 0) throw new IllegalThreadStateException();
            return exit;
        }
        @Override public long pid() { return -1; }
        @Override public void destroy() { finished.countDown(); }
    }
}
