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

/** Inspects Java syntax without compiling or running uploaded code. */
public final class TesterFiles {
    public record Source(String packageName, boolean runnable, Set<String> references) {
        public Source { references = Set.copyOf(references); }
    }

    private TesterFiles() { }

    public static boolean isTester(String filename, String source) {
        if (filename == null || !filename.endsWith(".java")) { return false; }
        return inspect(filename, source).runnable();
    }

    public static Source inspect(Path file) throws IOException {
        return inspect(file.getFileName().toString(), Files.readString(file));
    }

    public static Source inspect(String filename, String source) {
        String name = filename.replace('\\', '/');
        name = name.substring(name.lastIndexOf('/') + 1).replaceFirst("\\.java$", "");
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) { throw new IllegalStateException("A JDK is required to inspect tester Java files."); }
        JavaFileObject input = new SimpleJavaFileObject(URI.create("string:///Uploaded.java"), JavaFileObject.Kind.SOURCE) {
            @Override public CharSequence getCharContent(boolean ignoreEncodingErrors) { return source; }
        };
        DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
        try (StandardJavaFileManager files = compiler.getStandardFileManager(diagnostics, null, null)) {
            JavacTask task = (JavacTask) compiler.getTask(null, files, diagnostics,
                    List.of("-proc:none"), null, List.of(input));
            CompilationUnitTree unit = task.parse().iterator().next();
            boolean runnable = false;
            for (Tree declaration : unit.getTypeDecls()) {
                if (declaration instanceof ClassTree type && type.getSimpleName().contentEquals(name)) {
                    runnable = type.getMembers().stream().anyMatch(TesterFiles::isMain);
                }
            }
            Set<String> references = new TreeSet<>();
            Set<String> declared = new HashSet<>();
            new TreeScanner<Void, Void>() {
                @Override public Void visitIdentifier(IdentifierTree tree, Void unused) {
                    String identifier = tree.getName().toString();
                    if (!identifier.isEmpty() && Character.isUpperCase(identifier.charAt(0))) { references.add(identifier); }
                    return super.visitIdentifier(tree, unused);
                }
                @Override public Void visitVariable(VariableTree tree, Void unused) {
                    declared.add(tree.getName().toString());
                    return super.visitVariable(tree, unused);
                }
                @Override public Void visitClass(ClassTree tree, Void unused) {
                    declared.add(tree.getSimpleName().toString());
                    return super.visitClass(tree, unused);
                }
                @Override public Void visitTypeParameter(TypeParameterTree tree, Void unused) {
                    declared.add(tree.getName().toString());
                    return super.visitTypeParameter(tree, unused);
                }
                @Override public Void visitImport(ImportTree tree, Void unused) { return null; }
            }.scan(unit, null);
            references.removeAll(declared);
            List<String> wildcardImports = new ArrayList<>(List.of("java.lang"));
            for (ImportTree imported : unit.getImports()) {
                String qualified = imported.getQualifiedIdentifier().toString();
                if (qualified.endsWith(".*")) {
                    wildcardImports.add(qualified.substring(0, qualified.length() - 2));
                } else {
                    references.remove(qualified.substring(qualified.lastIndexOf('.') + 1));
                }
            }
            references.removeIf(reference -> wildcardImports.stream().anyMatch(pkg -> platformClass(pkg + "." + reference)));
            return new Source(unit.getPackageName() == null ? "" : unit.getPackageName().toString(), runnable, references);
        } catch (IOException e) {
            throw new IllegalStateException("Could not inspect tester Java source.", e);
        }
    }

    private static boolean isMain(Tree member) {
        if (!(member instanceof MethodTree method) || !method.getName().contentEquals("main")
                || !method.getModifiers().getFlags().containsAll(Set.of(Modifier.PUBLIC, Modifier.STATIC))
                || method.getReturnType() == null || !method.getReturnType().toString().equals("void")
                || method.getParameters().size() != 1) { return false; }
        String parameter = method.getParameters().get(0).getType().toString();
        return parameter.equals("String[]") || parameter.equals("java.lang.String[]");
    }

    private static boolean platformClass(String name) {
        try { Class.forName(name, false, ClassLoader.getPlatformClassLoader()); return true; }
        catch (ClassNotFoundException | LinkageError unavailable) { return false; }
    }

    /** Follow local helpers; classes absent from the tester folder are student dependencies. */
    public static List<String> answerFiles(Path tester, Collection<String> configuredFiles) throws IOException {
        Map<String, Path> local = new HashMap<>();
        Set<String> binaries = new HashSet<>();
        try (var siblings = Files.list(tester.toAbsolutePath().getParent())) {
            for (Path sibling : siblings.filter(Files::isRegularFile).toList()) {
                String name = sibling.getFileName().toString();
                if (name.endsWith(".java")) { local.put(name.substring(0, name.length() - 5), sibling); }
                if (name.endsWith(".class")) { binaries.add(name.substring(0, name.length() - 6)); }
            }
        }
        Set<String> known = new HashSet<>(configuredFiles);
        Set<String> matched = new TreeSet<>();
        Set<String> missing = new TreeSet<>();
        Set<Path> visited = new HashSet<>();
        Deque<Path> pending = new ArrayDeque<>(List.of(tester.toAbsolutePath()));
        while (!pending.isEmpty()) {
            Path file = pending.pop();
            if (!visited.add(file)) { continue; }
            for (String reference : inspect(file).references()) {
                String answer = reference + ".java";
                if (known.contains(answer)) { matched.add(answer); }
                else if (local.containsKey(reference)) { pending.push(local.get(reference)); }
                else if (!binaries.contains(reference)) { missing.add(answer); }
            }
        }
        return List.copyOf(matched.isEmpty() ? missing : matched);
    }
}
