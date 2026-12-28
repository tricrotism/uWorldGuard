import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;
import java.util.zip.ZipFile;

/**
 * Finds a jar by name, or the jars that hold a class, without searching the whole drive.
 * Looks in the Gradle dependency cache, the local Maven repository, plugin/run and any folder
 * given after --in.
 */
public final class Find {

    private static final String USAGE = """
        usage: java tools/Find.java jar <part of the file name> [--in <folder>...]
               java tools/Find.java class <SimpleName or full.Name> [--in <folder>...]""";

    public static void main(final String[] args) throws IOException {
        if (args.length < 2 || args.length > 2 && !args[2].equals("--in")
            || !args[0].equals("jar") && !args[0].equals("class")) {
            System.err.println(USAGE);
            System.exit(2);
        }
        final String gradleHome = System.getenv("GRADLE_USER_HOME");
        final Path home = Path.of(System.getProperty("user.home"));
        final List<Path> roots = new ArrayList<>(List.of(
            (gradleHome == null ? home.resolve(".gradle") : Path.of(gradleHome)).resolve("caches/modules-2/files-2.1"),
            home.resolve(".m2/repository"),
            Path.of("plugin/run")));
        for (int i = 3; i < args.length; i++) {
            final Path folder = Path.of(args[i]);
            if (!Files.isDirectory(folder)) {
                System.err.println("Not a folder: " + folder);
                System.exit(2);
            }
            roots.add(folder);
        }

        final List<Path> jars = new ArrayList<>();
        for (final Path root : roots) {
            if (Files.isDirectory(root)) {
                try (Stream<Path> files = Files.walk(root)) {
                    files.filter(file -> file.toString().endsWith(".jar")).forEach(jars::add);
                }
            }
        }

        final List<String> found = args[0].equals("jar") ? named(jars, args[1]) : holding(jars, args[1]);
        found.forEach(System.out::println);
        if (found.isEmpty()) {
            System.err.println("Not found in " + jars.size() + " jars under " + roots);
            System.exit(1);
        }
    }

    private static List<String> named(final List<Path> jars, final String text) {
        final String wanted = text.toLowerCase(Locale.ROOT);
        return jars.stream()
            .filter(jar -> jar.getFileName().toString().toLowerCase(Locale.ROOT).contains(wanted))
            .map(Path::toString).sorted().toList();
    }

    private static List<String> holding(final List<Path> jars, final String name) {
        final String entry = name.replace('.', '/') + ".class";
        return jars.parallelStream().flatMap(jar -> {
            try (ZipFile zip = new ZipFile(jar.toFile())) {
                return zip.stream().map(Object::toString)
                    .filter(path -> path.equals(entry) || path.endsWith("/" + entry))
                    .map(path -> jar + "  " + path).toList().stream();
            } catch (final IOException e) {
                System.err.println("Skipped " + jar + ": " + e.getMessage());
                return Stream.empty();
            }
        }).sorted().toList();
    }
}
