package firefly520.fireflymc.story.chapter1;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.io.InputStream;
import java.lang.invoke.MethodType;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import net.minecraft.client.resources.model.Material;
import org.junit.jupiter.api.Test;

/**
 * Verifies Dedicated Server physical-side isolation for Chapter 1 and Prologue server code.
 *
 * <p>ModDevGradle's merged dev classpath includes {@code net.minecraft.client.*}, so a standard
 * unit test or GameTest would not notice {@link Class#getMethod} eagerly resolving a client-only
 * return type such as {@code net.minecraft.client.resources.model.Material}. These tests load a
 * realistic {@code NoticeBoardBlockTile}-shaped fixture through a {@link ClassLoader} that blocks
 * all {@code net.minecraft.client.*} classes, reproducing the exact Dedicated Server failure and
 * proving {@link ServerSafeMemberAccess} never triggers client class resolution.</p>
 */
class DedicatedServerIsolationTest {
    /**
     * Fixture mirroring Supplementaries' {@code NoticeBoardBlockTile}: declares an unrelated
     * public method returning client-only {@code net.minecraft.client.resources.model.Material}
     * alongside server-side {@code setWaxed(boolean)} / {@code isWaxed()} and a public boolean
     * field like {@code EntityMaid.rouletteAnimPlaying}.
     */
    public static final class ClientMethodBearingTileFixture {
        private Material cachedPattern;
        private boolean waxed;
        public boolean rouletteAnimPlaying;

        public Material getCachedPattern() {
            return cachedPattern;
        }

        public void setWaxed(boolean waxed) {
            this.waxed = waxed;
        }

        public boolean isWaxed() {
            return this.waxed;
        }
    }

    /**
     * Child-first loader for our fixture class that blocks every {@code net.minecraft.client.*}
     * class with {@link ClassNotFoundException}, simulating a real Dedicated Server JVM.
     */
    private static final class DedicatedServerBlockingClassLoader extends ClassLoader {
        private final String isolatedClassName;

        DedicatedServerBlockingClassLoader(ClassLoader parent, String isolatedClassName) {
            super(parent);
            this.isolatedClassName = isolatedClassName;
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (name.startsWith("net.minecraft.client.")) {
                throw new ClassNotFoundException("Blocked client-only class on Dedicated Server: " + name);
            }
            if (name.equals(isolatedClassName)) {
                Class<?> existing = findLoadedClass(name);
                if (existing != null) {
                    return existing;
                }
                String resource = name.replace('.', '/') + ".class";
                try (InputStream stream = getParent().getResourceAsStream(resource)) {
                    if (stream == null) {
                        throw new ClassNotFoundException(name);
                    }
                    byte[] bytecode = stream.readAllBytes();
                    Class<?> defined = defineClass(name, bytecode, 0, bytecode.length);
                    if (resolve) {
                        resolveClass(defined);
                    }
                    return defined;
                } catch (IOException exception) {
                    throw new ClassNotFoundException(name, exception);
                }
            }
            return super.loadClass(name, resolve);
        }
    }

    @Test
    void classGetMethodCrashesWithoutClientMaterialWhileServerSafeMemberAccessSucceeds() throws Exception {
        String fixtureName = ClientMethodBearingTileFixture.class.getName();
        ClassLoader dedicatedLoader =
            new DedicatedServerBlockingClassLoader(getClass().getClassLoader(), fixtureName);
        Class<?> isolatedClass = Class.forName(fixtureName, true, dedicatedLoader);
        Object tile = isolatedClass.getDeclaredConstructor().newInstance();

        // 1. Confirm the old Class.getMethod pattern reproduces the exact Dedicated Server crash.
        NoClassDefFoundError crash = assertThrows(
            NoClassDefFoundError.class,
            () -> isolatedClass.getMethod("setWaxed", boolean.class),
            "Class.getMethod must reproduce NoClassDefFoundError when Material is absent"
        );
        assertTrue(
            String.valueOf(crash.getMessage()).contains("net/minecraft/client/resources/model/Material")
                || (crash.getCause() != null
                    && String.valueOf(crash.getCause().getMessage())
                        .contains("net.minecraft.client.resources.model.Material")),
            "Unexpected NoClassDefFoundError details: " + crash
        );

        // 2. Confirm ServerSafeMemberAccess resolves only setWaxed(boolean)V and never loads Material.
        boolean invoked = ServerSafeMemberAccess.invokeVoid(
            tile,
            "setWaxed",
            MethodType.methodType(void.class, boolean.class),
            true
        );
        assertTrue(invoked, "ServerSafeMemberAccess.invokeVoid must invoke setWaxed(boolean)");

        boolean waxed = ServerSafeMemberAccess.invokeVirtual(
            tile,
            "isWaxed",
            MethodType.methodType(boolean.class),
            Boolean.class
        ).orElse(false);
        assertTrue(waxed, "setWaxed(true) must mutate tile state");

        // 3. Confirm ServerSafeMemberAccess.getBooleanField avoids eager Class.getField resolution too.
        assertEquals(
            Boolean.FALSE,
            ServerSafeMemberAccess.getBooleanField(tile, "rouletteAnimPlaying").orElseThrow()
        );

        // 4. Confirm missing optional methods return cleanly without touching client classes.
        assertFalse(ServerSafeMemberAccess.invokeVoid(
            tile,
            "nonExistentMethod",
            MethodType.methodType(void.class)
        ));
    }

    @Test
    void serverSafeMemberAccessRejectsClientClassInRequestedSignature() {
        Object dummy = new Object();
        assertThrows(
            IllegalArgumentException.class,
            () -> ServerSafeMemberAccess.invokeVirtual(
                dummy,
                "getCachedPattern",
                MethodType.methodType(Material.class),
                Object.class
            ),
            "ServerSafeMemberAccess must refuse any signature referencing net.minecraft.client.*"
        );
    }

    @Test
    void storyServerProductionSourcesContainNoClientImportsOrEagerReflection() throws IOException {
        Path storyRoot = Path.of("src", "main", "java", "firefly520", "fireflymc", "story");
        assertTrue(Files.isDirectory(storyRoot), "Expected story source directory at " + storyRoot);

        Pattern forbiddenClientRef = Pattern.compile("\\bnet\\.minecraft\\.client\\.[A-Za-z_]");
        Pattern forbiddenEagerReflection = Pattern.compile(
            "\\.(getMethod|getDeclaredMethod|getMethods|getDeclaredMethods|getField|getDeclaredField|getFields|getDeclaredFields)\\s*\\("
        );

        List<String> violations = new ArrayList<>();
        try (var stream = Files.walk(storyRoot)) {
            List<Path> javaFiles = stream
                .filter(Files::isRegularFile)
                .filter(path -> path.getFileName().toString().endsWith(".java"))
                .filter(path -> !path.getFileName().toString().endsWith("GameTests.java"))
                .sorted()
                .toList();
            for (Path file : javaFiles) {
                String rel = storyRoot.relativize(file).toString().replace('\\', '/');
                List<String> lines = Files.readAllLines(file);
                for (int i = 0; i < lines.size(); i++) {
                    String line = lines.get(i);
                    String trimmed = line.trim();
                    if (trimmed.startsWith("//") || trimmed.startsWith("*")) {
                        continue;
                    }
                    if (forbiddenClientRef.matcher(line).find()) {
                        violations.add(rel + ":" + (i + 1) + " references net.minecraft.client.*: " + trimmed);
                    }
                    // Chapter1Networking.java invokes Chapter1DialogueClient only behind FMLEnvironment.dist == Dist.CLIENT
                    if (!rel.equals("chapter1/network/Chapter1Networking.java")
                        && forbiddenEagerReflection.matcher(line).find()) {
                        violations.add(rel + ":" + (i + 1) + " uses eager reflection: " + trimmed);
                    }
                }
            }
        }

        assertTrue(
            violations.isEmpty(),
            "Found Dedicated-Server unsafe client references or eager reflection in story/:\n"
                + String.join("\n", violations)
        );
    }
}
