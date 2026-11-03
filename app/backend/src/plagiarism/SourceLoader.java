package plagiarism;

import plagiarism.Fingerprinter.Fingerprint;
import plagiarism.JavaTokenizer.Token;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

import filesystem.FileTree;

/** Reads students' answers from an arranged folder, {@code <arranged>/<username>/<question>/*.java}. */
final class SourceLoader {

    private final JavaTokenizer tokenizer = new JavaTokenizer();
    private final Fingerprinter fingerprinter;
    private final String testerSuffix;

    SourceLoader(Fingerprinter fingerprinter, String testerSuffix) {
        this.fingerprinter = fingerprinter;
        this.testerSuffix = testerSuffix.toLowerCase(Locale.ROOT);
    }

    /** One folder per student, sorted by name. */
    static List<Path> studentFolders(Path arranged) throws IOException {
        if (!Files.isDirectory(arranged)) {
            throw new IOException("Arranged submissions folder not found: " + arranged.toAbsolutePath());
        }
        List<Path> students = new ArrayList<>();
        for (Path child : FileTree.list(arranged)) {
            if (Files.isDirectory(child) && !child.getFileName().toString().startsWith(".")) {
                students.add(child);
            }
        }
        Collections.sort(students);
        return students;
    }

    /** One student's answer to one question, or null when the folder has no Java files. */
    SourceDocument load(String username, String question, Path questionFolder) throws IOException {
        List<Path> javaFiles = javaFiles(questionFolder);
        if (javaFiles.isEmpty()) {
            return null;
        }
        List<SourceDocument.SourceFile> files = new ArrayList<>();
        List<Fingerprint> fingerprints = new ArrayList<>();
        for (Path path : javaFiles) {
            String source = read(path);
            List<Token> tokens = tokenizer.tokenize(source);
            fingerprints.addAll(fingerprinter.winnow(tokens, files.size()));

            String name = questionFolder.relativize(path).toString().replace('\\', '/');
            List<String> lines = Arrays.asList(source.split("\\R", -1));
            files.add(new SourceDocument.SourceFile(name, lines, tokens));
        }
        return new SourceDocument(username, question, files, fingerprints);
    }

    /** The student's own Java files in the folder and below it; testers are left out. */
    private List<Path> javaFiles(Path folder) throws IOException {
        if (!Files.isDirectory(folder)) {
            return List.of();
        }
        List<Path> javaFiles = new ArrayList<>();
        for (Path path : FileTree.walk(folder)) {
            if (Files.isRegularFile(path) && isStudentSource(path)) {
                javaFiles.add(path);
            }
        }
        Collections.sort(javaFiles);
        return javaFiles;
    }

    private boolean isStudentSource(Path file) {
        String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
        return name.endsWith(".java") && !name.endsWith(testerSuffix);
    }

    /** Student files are usually UTF-8; fall back to Latin-1 so one odd file never stops the check. */
    private static String read(Path file) throws IOException {
        byte[] bytes = Files.readAllBytes(file);
        try {
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException notUtf8) {
            return new String(bytes, StandardCharsets.ISO_8859_1);
        }
    }
}
