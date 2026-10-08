package autograder;

import java.io.File;
import java.nio.file.Path;
import java.nio.file.Paths;

public class Main {

    public static void main(String[] args) {

        // File submissions = new File(
        // "Java-Auto-Grader-OOP\\data\\unzipped-student-sub");

        // File testers = new File(
        // "Java-Auto-Grader-OOP\\data\\Tester-Files");

        Path submissions = Paths.get("data", "unzipped-student-sub");
        Path testers = Paths.get("data", "Tester-Files");

        testers = FileChecker.findTesterFolder(Paths.get("data"));

        if (testers == null) {
            System.out.println("Tester-Files folder not found.");
            return;
        }

        for (File student : submissions.toFile().listFiles()) {

            if (!student.isDirectory())
                continue;

            System.out.println("\n===== " + student.getName() + " =====");

            TesterRunner.testStudent(
                    student.getPath(),
                    testers.toFile().getPath());
        }
    }
}