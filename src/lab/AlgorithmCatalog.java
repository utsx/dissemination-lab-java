package lab;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.jar.JarFile;

import static java.lang.reflect.Modifier.isAbstract;

final class AlgorithmCatalog {
    private static final String PACKAGE = "lab.algorithms";
    private static final String JAR_PREFIX = "lab/algorithms/";
    // Keep existing exports and legends in their original order; extensions follow by ID.
    private static final List<String> BUILT_IN_ORDER =
            List.of("unicast", "multicast", "broadcast", "push", "push-fanout", "push-pull");

    private AlgorithmCatalog() {}

    static List<DisseminationAlgorithm> discover() {
        var algorithms = new ArrayList<DisseminationAlgorithm>();
        var ids = new HashSet<String>();
        for (String className : classNames()) {
            try {
                Class<?> type = Class.forName(className, false, Main.class.getClassLoader());
                if (!DisseminationAlgorithm.class.isAssignableFrom(type) || isAbstract(type.getModifiers())) {
                    continue;
                }
                var constructor = type.asSubclass(DisseminationAlgorithm.class).getDeclaredConstructor();
                if (!constructor.trySetAccessible()) {
                    throw new IllegalStateException("Cannot access algorithm constructor: " + className);
                }
                var algorithm = constructor.newInstance();
                String id = algorithm.id();
                if (id == null || !id.matches("[a-z][a-z0-9-]*")) {
                    throw new IllegalStateException("Invalid algorithm ID in " + className + ": " + id);
                }
                if (!ids.add(id)) {
                    throw new IllegalStateException("Duplicate algorithm ID: " + id);
                }
                algorithms.add(algorithm);
            } catch (ReflectiveOperationException exception) {
                throw new IllegalStateException("Cannot load algorithm " + className
                        + " (a no-argument constructor is required)", exception);
            }
        }
        if (algorithms.isEmpty()) {
            throw new IllegalStateException("No algorithms found in " + PACKAGE);
        }
        algorithms.sort(Comparator.comparingInt((DisseminationAlgorithm algorithm) -> order(algorithm.id()))
                .thenComparing(DisseminationAlgorithm::id));
        return List.copyOf(algorithms);
    }

    static DisseminationAlgorithm find(List<DisseminationAlgorithm> algorithms, String id) {
        return algorithms.stream().filter(algorithm -> algorithm.id().equals(id)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("unknown method: " + id));
    }

    private static int order(String id) {
        int index = BUILT_IN_ORDER.indexOf(id);
        return index < 0 ? BUILT_IN_ORDER.size() : index;
    }

    private static List<String> classNames() {
        try {
            Path location = Path.of(Main.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            if (Files.isDirectory(location)) {
                return scanDirectory(location.resolve(JAR_PREFIX), ".class");
            }
            if (location.getFileName().toString().endsWith(".java")) {
                return scanDirectory(location.resolveSibling("algorithms"), ".java");
            }
            try (var jar = new JarFile(location.toFile())) {
                return jar.stream().filter(entry -> !entry.isDirectory())
                        .map(entry -> entry.getName())
                        .filter(name -> name.startsWith(JAR_PREFIX) && isTopLevel(name, ".class"))
                        .map(name -> className(name.substring(JAR_PREFIX.length()), ".class"))
                        .sorted().toList();
            }
        } catch (IOException | URISyntaxException exception) {
            throw new IllegalStateException("Cannot discover algorithms in " + PACKAGE, exception);
        }
    }

    private static List<String> scanDirectory(Path directory, String suffix) throws IOException {
        try (var files = Files.walk(directory)) {
            return files.filter(Files::isRegularFile)
                    .map(directory::relativize)
                    .map(Path::toString)
                    .filter(name -> isTopLevel(name, suffix))
                    .map(name -> className(name, suffix))
                    .sorted().toList();
        }
    }

    private static boolean isTopLevel(String path, String suffix) {
        return path.endsWith(suffix) && !path.contains("$")
                && !path.endsWith("package-info" + suffix);
    }

    private static String className(String relativePath, String suffix) {
        return PACKAGE + "." + relativePath.substring(0, relativePath.length() - suffix.length())
                .replace('/', '.').replace('\\', '.');
    }
}
