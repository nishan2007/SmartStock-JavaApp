package services;

import java.nio.file.Path;

/** Isolated store for exercising the real chunk protocol from SmartStudio tests. */
public final class StudioTemplateTestServer {
    private StudioTemplateTestServer() {}

    public static StudioTemplateLibraryRouter sublimation(Path root) {
        var cloud = new StudioTemplateStore.Cloud() {
            public void upload(String id, Path file) { throw new AssertionError("Unexpected cloud upload"); }
            public boolean download(String id, Path file) { throw new AssertionError("Unexpected cloud download"); }
        };
        var store = new StudioPublicationTemplateStore(root, cloud, "SUBLIMATION");
        return new StudioTemplateLibraryRouter(java.util.Map.of(1, "Test"), java.util.Set.of(1), 1,
                (location, request) -> store.execute(location, 7, request));
    }
}
