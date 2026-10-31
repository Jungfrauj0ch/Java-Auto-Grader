package ui.javelit;

import java.util.*;

/** Checks uploaded filenames for duplicate submissions before starting a grading job. */
public final class SubmissionUploads {
    private SubmissionUploads() { }

    /**
     * Returns a correction for an obvious conflict, or an empty string.
     * The backend still validates ZIP contents and all other input rules.
     */
    public static String problem(List<String> filenames, Collection<String> questionNames) {
        Set<String> questions = new HashSet<>();
        for (String question : questionNames) {
            questions.add(question.toLowerCase(Locale.ROOT));
        }
        List<String> files = new ArrayList<>();
        Set<String> possibleFolders = new HashSet<>();
        for (String filename : filenames) {
            if (filename == null || filename.isBlank()) {
                continue; // The upload writer reports invalid filenames separately.
            }
            String file = filename.replace('\\', '/');
            files.add(file);
            String[] parts = file.split("/");
            for (int i = 0; i < parts.length - 1; i++) {
                if (questions.contains(parts[i].toLowerCase(Locale.ROOT))) {
                    possibleFolders.add(String.join("/", Arrays.copyOf(parts, i)));
                }
            }
        }

        // Like PreparedInputs, recognize outer student folders first. ZIPs inside
        // those folders are resources belonging to that student, not submissions.
        List<String> folders = new ArrayList<>();
        for (String folder : possibleFolders.stream().sorted(Comparator.comparingInt(String::length)
                .thenComparing(Comparator.naturalOrder())).toList()) {
            if (!insideAny(folder, folders)) {
                folders.add(folder);
            }
        }
        List<String> archives = new ArrayList<>();
        for (String file : files) {
            if (file.toLowerCase(Locale.ROOT).endsWith(".zip") && !name(file).startsWith(".")
                    && !insideAny(file, folders)) {
                archives.add(file);
            }
        }

        List<String> submissions = new ArrayList<>(folders);
        submissions.addAll(archives);
        Collections.sort(submissions);
        Map<String, String> folderNames = new HashMap<>();
        Map<String, String> identities = new HashMap<>();
        for (String submission : submissions) {
            String student = name(submission);
            if (archives.contains(submission)) {
                student = student.substring(0, student.length() - 4);
            }
            // These are the same two comparisons used by RunWorkspace.
            String folder = student.toLowerCase(Locale.ROOT).replaceFirst("[. ]+$", "");
            String identity = student.trim().toLowerCase(Locale.ROOT).replaceFirst("^\\d{4}-\\d{4}-", "");
            String previousFolder = folderNames.putIfAbsent(folder, submission);
            String previousIdentity = identities.putIfAbsent(identity, submission);
            String previous = previousFolder != null ? previousFolder : previousIdentity;
            if (previous != null) {
                return "The selected folder includes more than one submission for the same student: \""
                        + previous + "\" and \"" + submission + "\". "
                        + "A parent folder can include original ZIPs and copies from earlier grading runs. "
                        + correction(archives, folders);
            }
        }
        return "";
    }

    private static String correction(List<String> archives, List<String> folders) {
        String guidance = "Expand Step 1 and choose a folder containing only one submission per student. "
                + "Keep original ZIPs separate from extracted copies and previous grading output.";
        if (!archives.isEmpty()) {
            String parent = parent(archives.get(0));
            boolean oneFolder = !parent.isEmpty()
                    && archives.stream().allMatch(file -> parent(file).equals(parent));
            boolean containsCopies = folders.stream().anyMatch(folder -> inside(folder, parent));
            Set<String> identities = new HashSet<>();
            Set<String> folderNames = new HashSet<>();
            boolean unique = true;
            for (String archive : archives) {
                String student = name(archive).replaceFirst("(?i)\\.zip$", "").toLowerCase(Locale.ROOT);
                String identity = student.trim().replaceFirst("^\\d{4}-\\d{4}-", "");
                if (!folderNames.add(student.replaceFirst("[. ]+$", "")) || !identities.add(identity)) {
                    unique = false;
                }
            }
            // A recommendation must keep every student, including those uploaded
            // only as extracted folders rather than ZIPs.
            boolean allStudentsIncluded = folders.stream().allMatch(folder -> {
                String student = name(folder).toLowerCase(Locale.ROOT);
                return folderNames.contains(student.replaceFirst("[. ]+$", ""))
                        || identities.contains(student.trim().replaceFirst("^\\d{4}-\\d{4}-", ""));
            });
            if (oneFolder && !containsCopies && unique) {
                String count = archives.size() + " ZIP " + (archives.size() == 1 ? "file" : "files");
                if (allStudentsIncluded) {
                    return "Expand Step 1 and replace the selection with \"" + parent + "\" (" + count
                            + "). Choose that submissions folder, not its parent.";
                }
                return guidance + " If you intended to grade only the " + count + ", select \""
                        + parent + "\" instead of its parent.";
            }
        }
        return guidance;
    }

    private static boolean insideAny(String path, List<String> folders) {
        return folders.stream().anyMatch(folder -> inside(path, folder));
    }

    private static boolean inside(String path, String folder) {
        String lower = path.toLowerCase(Locale.ROOT);
        String prefix = folder.toLowerCase(Locale.ROOT);
        return prefix.isEmpty() || lower.equals(prefix) || lower.startsWith(prefix + "/");
    }

    private static String name(String path) {
        return path.substring(path.lastIndexOf('/') + 1);
    }

    private static String parent(String path) {
        int slash = path.lastIndexOf('/');
        return slash < 0 ? "" : path.substring(0, slash);
    }
}
