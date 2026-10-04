import java.io.File;

public class Main {

    public static void main(String[] args) {

        File submissions = new File(
                "C:\\Users\\sweem\\OneDrive - Singapore Management University\\Java-Auto-Grader-OOP\\data\\unzipped-student-sub");

        File testers = new File(
                "C:\\Users\\sweem\\OneDrive - Singapore Management University\\Java-Auto-Grader-OOP\\data\\Tester-Files");

        for (File student : submissions.listFiles()) {

            if (!student.isDirectory())
                continue;

            System.out.println("\n===== " + student.getName() + " =====");

            TesterRunner.testStudent(
                    student.getPath(),
                    testers.getPath());
        }
    }
}