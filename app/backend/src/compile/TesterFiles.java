
package compile;

import com.sun.source.tree.*;
import com.sun.source.util.JavacTask;
import com.sun.source.util.TreeScanner;

import javax.lang.model.element.Modifier;
import javax.tools.*;

import java.io.IOException;
import java.net.URI;
import java.nio.file.*;
import java.util.*;

/**
 * Inspects Java tester files without compiling or executing them.
 */
public final class TesterFiles {

    private static final String JAVA_EXTENSION = ".java";
    private static final String CLASS_EXTENSION = ".class";

    public record Source(
            String packageName,
            boolean runnable,
            Set<String> references) {

        public Source {
            references = Set.copyOf(references);
        }
    }

    private TesterFiles() {
    }

    // Public API

    public static boolean isTester(String filename, String source) {
        return filename != null
                && filename.endsWith(JAVA_EXTENSION)
                && inspect(filename, source).runnable();
    }

    public static Source inspect(Path file) throws IOException {
        return inspect(
                file.getFileName().toString(),
                Files.readString(file));
    }

    public static Source inspect(String filename, String source) {
        CompilationUnitTree tree = parseSource(source);

        String packageName = tree.getPackageName() == null
                ? ""
                : tree.getPackageName().toString();

        String className = getClassName(filename);

        return new Source(
                packageName,
                hasMainMethod(tree, className),
                findReferences(tree));
    }

    /**
     * AI-generated (OpenAI Codex): follows helper dependencies without revisiting
     * files, separating configured student answers from local helpers and compiled
     * classes.
     * Finds student answer files referenced by a tester
     * and its local Java helpers.
     */
    public static List<String> answerFiles(
            Path tester,
            Collection<String> configuredFiles) throws IOException {

        Path directory = tester.toAbsolutePath().getParent();

        Map<String, Path> localFiles = new HashMap<>();
        Set<String> binaries = new HashSet<>();
        try (DirectoryStream<Path> files = Files.newDirectoryStream(directory)) {
            for (Path file : files) {
                if (!Files.isRegularFile(file)) {
                    continue;
                }
                String filename = file.getFileName().toString();
                if (filename.endsWith(JAVA_EXTENSION)) {
                    localFiles.put(
                            filename.substring(0, filename.length() - JAVA_EXTENSION.length()),
                            file);
                } else if (filename.endsWith(CLASS_EXTENSION)) {
                    binaries.add(
                            filename.substring(0, filename.length() - CLASS_EXTENSION.length()));
                }
            }
        }

        Set<String> answers = new TreeSet<>();
        Set<String> missing = new TreeSet<>();
        Set<Path> visited = new HashSet<>();

        Deque<Path> pending = new ArrayDeque<>();
        pending.push(tester.toAbsolutePath());

        Set<String> configured = new HashSet<>(configuredFiles);

        while (!pending.isEmpty()) {
            Path file = pending.pop();

            if (!visited.add(file)) {
                continue;
            }

            for (String reference : inspect(file).references()) {
                String answer = reference + JAVA_EXTENSION;

                if (configured.contains(answer)) {
                    answers.add(answer);

                } else if (localFiles.containsKey(reference)) {
                    pending.push(localFiles.get(reference));

                } else if (!binaries.contains(reference)) {
                    missing.add(answer);
                }
            }
        }

        return List.copyOf(answers.isEmpty() ? missing : answers);
    }

    // Parsing - reads the structure and does not run

    // AI-generated (OpenAI Codex): parses in-memory Java source into an AST without
    // executing it or running processors.
    private static CompilationUnitTree parseSource(String source) {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();

        if (compiler == null) {
            throw new IllegalStateException("JDK required for Java source inspection.");
        }

        JavaFileObject input = new SimpleJavaFileObject(
                // compiler uses it for the file name in error messages and to identify the
                // file.
                URI.create("string:///Uploaded.java"),
                // marks it as Java source
                JavaFileObject.Kind.SOURCE) {

            @Override
            // makes the compiler read the text from the source string.
            public CharSequence getCharContent(boolean ignoreEncodingErrors) {
                return source;
            }
        };

        DiagnosticListener<JavaFileObject> diagnostics = diagnostic -> {
            // Syntax diagnostics are intentionally ignored.
        };

        try (StandardJavaFileManager manager = compiler.getStandardFileManager(diagnostics, null, null)) {

            JavacTask task = (JavacTask) compiler.getTask(
                    null,
                    manager,
                    diagnostics,
                    List.of("-proc:none"),
                    null,
                    List.of(input));

            return task.parse().iterator().next();

        } catch (IOException e) {
            throw new IllegalStateException("Failed to parse Java source.", e);
        }
    }

    // Main Method Detection

    private static boolean hasMainMethod(
            CompilationUnitTree tree,
            String className) {

        // getTypeDecls() gets its top-level type declarations.

        for (Tree declaration : tree.getTypeDecls()) {
            if (!(declaration instanceof ClassTree javaClass)) {
                continue;
            }

            if (!javaClass.getSimpleName().contentEquals(className)) {
                continue;
            }

            for (Tree member : javaClass.getMembers()) {
                if (isMainMethod(member)) {
                    return true;
                }
            }
            return false;
        }

        return false;
    }

    private static boolean isMainMethod(Tree member) {
        if (!(member instanceof MethodTree method)) {
            return false;
        }

        Set<Modifier> modifiers = method.getModifiers().getFlags();

        if (!method.getName().contentEquals("main")
                || !modifiers.containsAll(Set.of(Modifier.PUBLIC, Modifier.STATIC))
                || method.getReturnType() == null
                || !method.getReturnType().toString().equals("void")
                || method.getParameters().size() != 1) {
            return false;
        }

        String parameter = method.getParameters().get(0).getType().toString();

        return parameter.equals("String[]")
                || parameter.equals("java.lang.String[]");
    }

    // --------------------------------------------------
    // Dependency Detection
    // --------------------------------------------------

    // AI-generated (OpenAI Codex): collects candidate class references and filters
    // imported library types.
    private static Set<String> findReferences(CompilationUnitTree tree) {
        // walks the whole tree and collects names that look like class references.

        ReferenceScanner scanner = new ReferenceScanner();
        scanner.scan(tree, null);

        Set<String> references = scanner.getReferences();

        List<String> importedPackages = new ArrayList<>();

        importedPackages.add("java.lang");

        for (ImportTree imported : tree.getImports()) {

            String name = imported.getQualifiedIdentifier().toString();
            if (name.endsWith(".*")) {
                importedPackages.add(name.substring(0, name.length() - 2));
            } else {

                references.remove(name.substring(name.lastIndexOf('.') + 1));
            }
        }
        references.removeIf(name -> isLibraryClass(name, importedPackages));

        return references;
    }

    private static boolean isLibraryClass(
            String className,
            List<String> packages) {

        for (String packageName : packages) {
            try {
                Class.forName(
                        packageName + "." + className,
                        false,
                        ClassLoader.getPlatformClassLoader());

                return true;

            } catch (ClassNotFoundException | LinkageError ignored) {
                // Continue checking imported packages.
            }
        }

        return false;
    }

    // File Helpers

    private static String getClassName(String filename) {
        String name = filename.replace('\\', '/');
        String filenameOnly = name.substring(name.lastIndexOf('/') + 1);
        return filenameOnly.replaceFirst("\\.java$", "");
    }

    // AST Reference Scanner

    // Inherits the JDK’s AST traversal behaviour.

    private static final class ReferenceScanner extends TreeScanner<Void, Void> {

        private final Set<String> references = new TreeSet<>();
        private final Set<String> declared = new HashSet<>();

        @Override
        public Void visitIdentifier(IdentifierTree tree, Void unused) {
            String name = tree.getName().toString();

            if (!name.isEmpty() && Character.isUpperCase(name.charAt(0))) {
                references.add(name);
            }

            return super.visitIdentifier(tree, unused);
        }

        @Override
        public Void visitClass(ClassTree tree, Void unused) {
            // getSimpleName() returns the declared name of the class without its package.
            declared.add(tree.getSimpleName().toString());
            return super.visitClass(tree, unused);
        }

        @Override
        public Void visitVariable(VariableTree tree, Void unused) {
            declared.add(tree.getName().toString());
            return super.visitVariable(tree, unused);
        }

        @Override
        public Void visitTypeParameter(TypeParameterTree tree, Void unused) {
            declared.add(tree.getName().toString());
            return super.visitTypeParameter(tree, unused);
        }

        @Override
        public Void visitImport(ImportTree tree, Void unused) {
            return null;
        }

        private Set<String> getReferences() {
            references.removeAll(declared);
            return references;
        }
    }
}
